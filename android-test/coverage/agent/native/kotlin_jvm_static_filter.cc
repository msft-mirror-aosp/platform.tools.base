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

#include "tools/base/android-test/coverage/agent/native/kotlin_jvm_static_filter.h"

#include <cstddef>
#include <string>
#include <string_view>
#include <vector>

#include "slicer/code_ir.h"
#include "slicer/dex_bytecode.h"
#include "slicer/dex_format.h"
#include "slicer/dex_ir.h"
#include "tools/base/android-test/coverage/agent/native/code_ir_helpers.h"
#include "tools/base/android-test/coverage/agent/native/filter_interface.h"

namespace coverage {

namespace {

constexpr std::string_view kJvmStatic = "Lkotlin/jvm/JvmStatic;";
constexpr std::string_view kCompanion = "Companion";

// Returns true if `ir_method` takes parameters.
bool HasParameters(const ir::EncodedMethod* ir_method) {
  const ir::TypeList* parameters = ir_method->decl->prototype->param_types;
  return parameters != nullptr && !parameters->types.empty();
}

// Returns the bytecodes of `code_ir` that come before any line of the method,
// at most `max` of them.
std::vector<const lir::Bytecode*> BytecodesBeforeAnyLine(
    const lir::CodeIr& code_ir, size_t max) {
  std::vector<const lir::Bytecode*> bytecodes;
  LineNumberTracker line_tracker;
  for (auto* instr : code_ir.instructions) {
    if (bytecodes.size() == max || line_tracker.Advance(instr)) {
      break;
    }
    if (auto* bytecode = dynamic_cast<const lir::Bytecode*>(instr)) {
      bytecodes.push_back(bytecode);
    }
  }
  return bytecodes;
}

// Returns the register of operand `index` of `bytecode`, or -1.
int Register(const lir::Bytecode* bytecode, size_t index) {
  if (index >= bytecode->operands.size()) {
    return -1;
  }
  auto* reg = dynamic_cast<const lir::VReg*>(bytecode->operands[index]);
  return reg == nullptr ? -1 : static_cast<int>(reg->reg);
}

// Returns true if `bytecode` loads the class `class_name`, a descriptor, with
// const-class.
bool LoadsClass(const lir::Bytecode* bytecode, std::string_view class_name) {
  if (bytecode->opcode != dex::OP_CONST_CLASS ||
      bytecode->operands.size() < 2) {
    return false;
  }
  auto* type = dynamic_cast<const lir::Type*>(bytecode->operands[1]);
  return type != nullptr && type->ir_type != nullptr &&
         type->ir_type->descriptor != nullptr &&
         std::string_view(type->ir_type->descriptor->c_str()) == class_name;
}

// Returns the bytecode of the static method `ir_method` of the class
// `class_name` that should load the companion object: the first bytecode
// before any line or, in a method declared synchronized, the one after D8's
// entry of the monitor of the class (const-class of the class, then
// monitor-enter of its register), also before any line. Returns nullptr if
// there's no such bytecode.
const lir::Bytecode* BytecodeOfLoad(const ir::EncodedMethod* ir_method,
                                    const lir::CodeIr& code_ir,
                                    std::string_view class_name) {
  // At most the two bytecodes of the entry of the monitor, then the load.
  std::vector<const lir::Bytecode*> bytecodes =
      BytecodesBeforeAnyLine(code_ir, /*max=*/3);
  size_t load = 0;
  if ((ir_method->access_flags & dex::kAccDeclaredSynchronized) != 0 &&
      bytecodes.size() == 3 && LoadsClass(bytecodes[0], class_name) &&
      bytecodes[1]->opcode == dex::OP_MONITOR_ENTER &&
      Register(bytecodes[1], 0) == Register(bytecodes[0], 0)) {
    load = 2;
  }
  return load < bytecodes.size() ? bytecodes[load] : nullptr;
}

// Returns true if `bytecode` loads the companion object of the class
// `class_name`, a descriptor, from its field Companion.
bool LoadsCompanion(const lir::Bytecode* bytecode,
                    std::string_view class_name) {
  if (bytecode == nullptr || bytecode->opcode != dex::OP_SGET_OBJECT) {
    return false;
  }
  for (auto* operand : bytecode->operands) {
    if (auto* field = dynamic_cast<const lir::Field*>(operand)) {
      const ir::FieldDecl* decl = field->ir_field;
      return decl != nullptr && decl->name != nullptr &&
             decl->parent != nullptr && decl->parent->descriptor != nullptr &&
             std::string_view(decl->name->c_str()) == kCompanion &&
             std::string_view(decl->parent->descriptor->c_str()) == class_name;
    }
  }
  return false;
}

// Returns true if `ir_method` has an annotation of the type `descriptor` that
// is visible at runtime.
bool HasRuntimeAnnotation(const ir::EncodedMethod* ir_method,
                          std::string_view descriptor) {
  const ir::Class* ir_class = ir_method->decl->parent->class_def;
  if (ir_class == nullptr || ir_class->annotations == nullptr) {
    return false;
  }
  for (const ir::MethodAnnotation* method_annotation :
       ir_class->annotations->method_annotations) {
    if (method_annotation->method_decl != ir_method->decl ||
        method_annotation->annotations == nullptr) {
      continue;
    }
    for (const ir::Annotation* annotation :
         method_annotation->annotations->annotations) {
      if (annotation->visibility == dex::kVisibilityRuntime &&
          annotation->type != nullptr &&
          annotation->type->descriptor != nullptr &&
          std::string_view(annotation->type->descriptor->c_str()) ==
              descriptor) {
        return true;
      }
    }
  }
  return false;
}

}  // namespace

void KotlinJvmStaticFilter::Filter(const FilterContext& context,
                                   ir::EncodedMethod* ir_method,
                                   lir::CodeIr& code_ir, FilterOutput& output) {
  // The annotations are checked last: they are the slowest to look up.
  if ((ir_method->access_flags & dex::kAccStatic) == 0 ||
      HasParameters(ir_method) ||
      !LoadsCompanion(BytecodeOfLoad(ir_method, code_ir, context.class_name),
                      context.class_name) ||
      !HasRuntimeAnnotation(ir_method, kJvmStatic)) {
    return;
  }
  lir::Instruction* last = nullptr;
  for (auto* instr : code_ir.instructions) {
    last = instr;
  }
  output.Ignore(*code_ir.instructions.begin(), last);
}

REGISTER_KOTLIN_FILTER(KotlinJvmStaticFilter)

}  // namespace coverage
