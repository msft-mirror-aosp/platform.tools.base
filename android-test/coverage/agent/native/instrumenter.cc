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

#include <sys/types.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstring>
#include <limits>
#include <map>
#include <memory>
#include <optional>
#include <set>
#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

#include "slicer/code_ir.h"
#include "slicer/control_flow_graph.h"
#include "slicer/dex_bytecode.h"
#include "slicer/dex_format.h"
#include "slicer/dex_ir.h"
#include "slicer/dex_ir_builder.h"
#include "slicer/instrumentation.h"
#include "slicer/reader.h"
#include "slicer/writer.h"
#include "tools/base/android-test/coverage/agent/native/constructor_analyzer.h"
#include "tools/base/android-test/coverage/agent/native/filter_interface.h"
#include "tools/base/android-test/coverage/agent/native/metadata_collector.h"
#include "tools/base/android-test/coverage/agent/native/parameter_shifter.h"
#include "tools/base/android-test/coverage/agent/native/register_scanner.h"
#include "tools/base/android-test/coverage/agent/native/synthetic_filter.h"
#include "tools/base/android-test/coverage/agent/native/tagging_manager.h"
#include "tools/base/android-test/coverage/common/log.h"

namespace coverage {

bool Instrumenter::IsSyntheticOrCompilerGenerated(std::string_view class_name) {
  return class_name.find("$$") != std::string_view::npos ||
         class_name.find("$Lambda$") != std::string_view::npos ||
         class_name.find("$sam$") != std::string_view::npos ||
         class_name.find("$inlined$") != std::string_view::npos;
}

bool Instrumenter::IsSuspendFunctionOrLambda(std::string_view class_name,
                                             std::string_view method_name,
                                             std::string_view signature) {
  // Keep in sync with isSuspendFunction and isSuspendLambda in
  // ReportAggregator.kt.
  constexpr std::string_view kSuspendFunctionEnd =
      "Lkotlin/coroutines/Continuation;)Ljava/lang/Object;";
  if (signature.size() >= kSuspendFunctionEnd.size() &&
      signature.substr(signature.size() - kSuspendFunctionEnd.size()) ==
          kSuspendFunctionEnd) {
    return true;
  }
  return method_name == "invokeSuspend" &&
         signature == "(Ljava/lang/Object;)Ljava/lang/Object;" &&
         class_name.find('$') != std::string_view::npos;
}

namespace {

// Thread-safe unique counter for basic blocks across all instrumented classes.
std::atomic<uint32_t> g_next_block_id{0};

// An allocator for Slicer that uses JVMTI's allocation mechanism.
// This is necessary because ART will deallocate the redefined class bytes
// using JVMTI's Deallocate.
class JvmtiAllocator : public dex::Writer::Allocator {
 public:
  explicit JvmtiAllocator(jvmtiEnv* jvmti) : jvmti_(jvmti) {}

  void* Allocate(size_t size) override {
    unsigned char* alloc = nullptr;
    jvmtiError error = jvmti_->Allocate(size, &alloc);
    if (error != JVMTI_ERROR_NONE) {
      Log::E("Error: JVMTI Allocate failed. Error code: %d", error);
      return nullptr;
    }
    return reinterpret_cast<void*>(alloc);
  }

  void Free(void* ptr) override {
    if (ptr == nullptr) {
      return;
    }
    jvmti_->Deallocate(reinterpret_cast<unsigned char*>(ptr));
  }

 private:
  jvmtiEnv* jvmti_;
};

// Returns the number of branches of `switch_bytecode`: one for its default,
// where it falls through, and one for each other target of its cases. Cases
// that share a target, or that go to the default, add no branch. Returns 2 if
// the payload of the switch isn't found.
uint32_t SwitchBranchCount(const lir::Bytecode* switch_bytecode) {
  auto* location =
      switch_bytecode->operands.size() >= 2
          ? dynamic_cast<lir::CodeLocation*>(switch_bytecode->operands[1])
          : nullptr;
  lir::Instruction* payload = location != nullptr && location->label != nullptr
                                  ? location->label->next
                                  : nullptr;
  std::vector<const lir::Label*> targets;
  if (auto* packed = dynamic_cast<lir::PackedSwitchPayload*>(payload)) {
    targets.assign(packed->targets.begin(), packed->targets.end());
  } else if (auto* sparse = dynamic_cast<lir::SparseSwitchPayload*>(payload)) {
    for (const auto& switch_case : sparse->switch_cases) {
      targets.push_back(switch_case.target);
    }
  } else {
    return 2;
  }
  // The labels between the switch and the next bytecode mark its default.
  std::set<const lir::Label*> defaults;
  for (auto* node = switch_bytecode->next;
       node != nullptr && dynamic_cast<lir::Bytecode*>(node) == nullptr;
       node = node->next) {
    if (auto* label = dynamic_cast<lir::Label*>(node)) {
      defaults.insert(label);
    }
  }
  std::set<const lir::Label*> others;
  for (const lir::Label* target : targets) {
    if (defaults.count(target) == 0) {
      others.insert(target);
    }
  }
  return 1 + static_cast<uint32_t>(others.size());
}

// Whether `opcode` is a nop, a move or a check-cast. These instructions pad the
// code, copy values between registers or check their types, so they count only
// as one instruction of a line that has no other code, and the probe of a block
// goes before its first other instruction.
bool IsUncounted(dex::Opcode opcode) {
  return opcode == dex::OP_NOP ||
         (opcode >= dex::OP_MOVE && opcode <= dex::OP_MOVE_OBJECT_16) ||
         opcode == dex::OP_CHECK_CAST;
}

}  // namespace

Instrumenter* Instrumenter::instance_ = nullptr;

Instrumenter::Instrumenter(jvmtiEnv* jvmti, const std::string& inclusion_prefix,
                           std::optional<InclusionList> inclusion_list)
    : jvmti_(jvmti),
      inclusion_prefix_(inclusion_prefix),
      inclusion_list_(std::move(inclusion_list)) {
  instance_ = this;
  if (inclusion_list_.has_value()) {
    Log::I(
        "Coverage agent instrumenter initialized for the %zu classes of "
        "the class list",
        inclusion_list_->size());
  } else {
    Log::I("Coverage agent instrumenter initialized for prefix: %s",
           inclusion_prefix.c_str());
  }
}

Instrumenter::~Instrumenter() {
  if (instance_ == this) {
    instance_ = nullptr;
  }
}

/**
 * JVMTI callback for the ClassFileLoadHook event.
 */
void JNICALL Instrumenter::OnClassFileLoadHook(
    jvmtiEnv* jvmti, JNIEnv* jni, jclass class_being_redefined, jobject loader,
    const char* name, jobject protection_domain, jint class_data_len,
    const unsigned char* class_data, jint* new_class_data_len,
    unsigned char** new_class_data) {
  if (jvmti == nullptr || name == nullptr || class_data == nullptr ||
      class_data_len <= 0 || new_class_data_len == nullptr ||
      new_class_data == nullptr) {
    return;
  }

  if (instance_ == nullptr ||
      !instance_->ShouldInstrument(loader, name, class_being_redefined)) {
    return;
  }

  Log::I("Instrumenting class: %s (loader: %p)", name, loader);

  // The class name from JVMTI needs to be converted to a JNI descriptor.
  std::string descriptor = "L" + std::string(name) + ";";

  dex::Reader reader(class_data, class_data_len);
  auto class_index = reader.FindClassIndex(descriptor.c_str());
  if (class_index == dex::kNoIndex) {
    Log::W("Could not find class index for %s. Skipping instrumentation.",
           descriptor.c_str());
    return;
  }

  // Create an IR for only the specific class that ART is loading. This
  // effectively "prunes" the DEX so that the resulting byte array only contains
  // one class definition, which is a requirement for JVMTI class
  // redefinition/retransformation in ART.
  reader.CreateClassIr(class_index);
  auto dex_ir = reader.GetIr();
  if (dex_ir == nullptr) {
    Log::E("Slicer failed to generate IR for %s", descriptor.c_str());
    return;
  }

  bool modified =
      instance_->InstrumentClass(dex_ir, descriptor, /*loaded=*/true);

  if (!modified) {
    return;
  }

  dex::Writer writer(dex_ir);
  JvmtiAllocator allocator(jvmti);
  size_t new_image_size = 0;
  dex::u1* new_image = writer.CreateImage(&allocator, &new_image_size);

  if (new_image != nullptr) {
    if (new_image_size > std::numeric_limits<jint>::max()) {
      Log::E("Error: Generated DEX image size exceeds jint max for %s", name);
      jvmti->Deallocate(reinterpret_cast<unsigned char*>(new_image));
      return;
    }

    *new_class_data_len = static_cast<jint>(new_image_size);
    *new_class_data = reinterpret_cast<unsigned char*>(new_image);

    // After successful instrumentation, tag the class to avoid future redundant
    // instrumentation.
    if (class_being_redefined != nullptr) {
      jvmti->SetTag(class_being_redefined, kInstrumentedTag);
    } else {
      // On initial load, the class_being_redefined is null. We track it so we
      // can tag it in ClassPrepare.
      TaggingManager::Instance().TrackClass(descriptor);
    }
  } else {
    Log::E("Slicer failed to produce new DEX image for %s", name);
  }
}

bool Instrumenter::InstrumentClass(const std::shared_ptr<ir::DexFile>& dex_ir,
                                   const std::string& descriptor,
                                   bool loaded) const {
  // Pre-build the declaration for CoverageTracker.hit(int) once
  // per class to avoid redundant lookups for every method.
  ir::Builder builder(dex_ir);
  auto ir_proto = builder.GetProto(builder.GetType("V"),
                                   builder.GetTypeList({builder.GetType("I")}));

  auto hit_method_decl = builder.GetMethodDecl(
      builder.GetAsciiString("hit"), ir_proto,
      builder.GetType("Lcom/android/tools/coverage/CoverageTracker;"));

  // Extract class-level metadata (SourceFile and SMAP) and the context handed
  // to the coverage filters.
  std::string source_file = "";
  std::string smap = "";
  FilterContext filter_context;
  filter_context.class_name = descriptor;
  if (!dex_ir->classes.empty()) {
    auto& ir_class = dex_ir->classes.front();
    if (ir_class->source_file != nullptr) {
      source_file = ir_class->source_file->c_str();
    }
    filter_context.class_access_flags = ir_class->access_flags;
    if (ir_class->super_class != nullptr &&
        ir_class->super_class->descriptor != nullptr) {
      filter_context.super_class_name =
          ir_class->super_class->descriptor->c_str();
    }

    if (ir_class->annotations != nullptr &&
        ir_class->annotations->class_annotation != nullptr) {
      for (auto* anno : ir_class->annotations->class_annotation->annotations) {
        if (anno->type == nullptr || anno->type->descriptor == nullptr) {
          continue;
        }
        const char* anno_descriptor = anno->type->descriptor->c_str();
        filter_context.class_annotations.insert(anno_descriptor);
        if (strcmp(anno_descriptor,
                   "Ldalvik/annotation/SourceDebugExtension;") == 0) {
          for (auto* elem : anno->elements) {
            if (elem->name != nullptr &&
                strcmp(elem->name->c_str(), "value") == 0) {
              if (elem->value->type == dex::kEncodedString) {
                smap = elem->value->u.string_value->c_str();
              }
            }
          }
        }
      }
    }
  }
  filter_context.source_file = source_file;
  filter_context.smap = smap;

  MetadataCollector& collector = MetadataCollector::Instance();
  auto* class_meta =
      loaded ? collector.AddClass(descriptor, source_file, smap)
             : collector.AddUnloadedClass(descriptor, source_file, smap);

  bool modified = false;
  for (auto& ir_class : dex_ir->classes) {
    for (auto& method : ir_class->virtual_methods) {
      if (InstrumentMethod(method, hit_method_decl, dex_ir, class_meta,
                           filter_context)) {
        modified = true;
      }
    }
    for (auto& method : ir_class->direct_methods) {
      if (InstrumentMethod(method, hit_method_decl, dex_ir, class_meta,
                           filter_context)) {
        modified = true;
      }
    }
  }
  return modified;
}

void Instrumenter::AddUnloadedClasses(const unsigned char* dex, size_t size) {
  const auto start = std::chrono::steady_clock::now();
  dex::Reader index(dex, size);
  const auto class_defs = index.ClassDefs();
  const auto type_ids = index.TypeIds();
  int added = 0;
  for (dex::u4 class_index = 0; class_index < class_defs.size();
       ++class_index) {
    std::string descriptor = index.GetStringMUTF8(
        type_ids[class_defs[class_index].class_idx].descriptor_idx);
    if (descriptor.size() < 3 || descriptor.front() != 'L' ||
        descriptor.back() != ';') {
      continue;
    }
    std::string_view class_name(descriptor.data() + 1, descriptor.size() - 2);
    if (!MatchesInclusionFilter(class_name) ||
        MetadataCollector::Instance().HasClass(descriptor)) {
      continue;
    }

    Log::I("Adding class that never loaded: %s", descriptor.c_str());

    // Like for a loaded class, create an IR for only this class.
    dex::Reader reader(dex, size);
    reader.CreateClassIr(class_index);
    auto dex_ir = reader.GetIr();
    if (dex_ir == nullptr) {
      Log::E("Slicer failed to generate IR for %s", descriptor.c_str());
      continue;
    }
    InstrumentClass(dex_ir, descriptor, /*loaded=*/false);
    ++added;
  }
  const auto elapsed_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                              std::chrono::steady_clock::now() - start)
                              .count();
  Log::I("Added %d classes that never loaded in %lld ms.", added,
         static_cast<long long>(elapsed_ms));
}

bool Instrumenter::InstrumentMethod(
    ir::EncodedMethod* ir_method, ir::MethodDecl* hit_method_decl,
    const std::shared_ptr<ir::DexFile>& dex_ir,
    android::tools::coverage::proto::ClassMetadata* class_meta,
    const FilterContext& filter_context) const {
  if (ir_method->code == nullptr) {
    return false;  // Abstract or native method
  }

  std::string_view name(ir_method->decl->name->c_str());
  const bool is_constructor = (name == "<init>");
  // Kotlin compiles the default values of constructor parameters into a
  // synthetic constructor that evaluates them and calls the primary one.
  const bool is_default_arguments_constructor =
      ConstructorAnalyzer::IsDefaultArgumentsConstructor(ir_method);
  // It compiles those of function parameters into a synthetic $default method
  // that evaluates them and calls the function.
  constexpr std::string_view kDefaultSuffix = "$default";
  const bool is_default_arguments_method =
      filter_context.IsKotlinClass() && name.size() >= kDefaultSuffix.size() &&
      name.substr(name.size() - kDefaultSuffix.size()) == kDefaultSuffix;

  // Skip synthetic compiler-generated methods unless they contain user lambdas,
  // Compose logic or default values.
  if (ir_method->access_flags & dex::kAccSynthetic) {
    // We allow synthetic methods if they are likely user-authored lambda bodies
    // or Compose helpers.
    if (!is_default_arguments_constructor && !is_default_arguments_method &&
        name.find("invoke") == std::string_view::npos &&
        name.find("lambda") == std::string_view::npos &&
        name.find("Composable") == std::string_view::npos) {
      return false;
    }
  }

  lir::CodeIr code_ir(ir_method, dex_ir);

  std::vector<lir::Instruction*> super_calls;
  lir::Instruction* last_super_call = nullptr;
  if (is_default_arguments_constructor) {
    last_super_call =
        ConstructorAnalyzer::FindDefaultArgumentsDelegation(code_ir);
    if (last_super_call == nullptr) {
      Log::I(
          "Constructor for default arguments of %s has an unexpected format. "
          "Skipping.",
          ir_method->decl->parent->descriptor->c_str());
      return false;
    }
    super_calls.push_back(last_super_call);
  } else if (is_constructor) {
    super_calls = ConstructorAnalyzer::FindSuperCallInstructions(code_ir, name);
    if (super_calls.empty()) {
      Log::I("Constructor %s has missing super delegation. Skipping.",
             ir_method->decl->name->c_str());
      return false;
    }
    // Find the topologically last super call in the instructions list
    for (auto* instr : code_ir.instructions) {
      for (auto* super_call : super_calls) {
        if (instr == super_call) {
          last_super_call = super_call;
        }
      }
    }
  }

  // Track the original first bytecode instruction before register allocation to
  // align probes safely after Slicer's prologue.
  lir::Instruction* orig_first_instr = nullptr;
  if (is_constructor) {
    orig_first_instr = last_super_call->next;
  } else {
    for (auto* instr : code_ir.instructions) {
      if (dynamic_cast<lir::Bytecode*>(instr) != nullptr) {
        orig_first_instr = instr;
        break;
      }
    }
  }

  // 1. Resolve a scratch register to hold our block IDs.
  // We bypass Slicer's AllocateScratchRegs to avoid unstable global register
  // renumbering, which is highly prone to generating out-of-bounds register
  // VerifyErrors in large, complex classes (such as Jetpack Compose screens).
  // Instead, we use a hybrid allocator:
  //
  // Fast Path: Scan the method's existing bytecode instructions to check if
  // there is an untouched/unused register index < 16. If so, we use it directly
  // as our scratch register, requiring zero frame modifications and zero
  // parameter-shifting.
  dex::u4 scratch_reg = 0;
  bool found_unused = false;
  // Restored on exits that give up after the slow path below grew the frame:
  // the instructions only match the larger frame after code_ir.Assemble().
  const dex::u2 original_registers = ir_method->code->registers;

  if (is_default_arguments_constructor) {
    // Its probes all go right before its final return-void, where no register
    // is read anymore, so v0 is free. This is intentional: all of its default
    // values count as covered whenever it finishes.
    // TODO: Probe each block before this(...), so that only the default values
    // that were evaluated count as covered.
    found_unused = true;
  } else {
    scratch_reg = RegisterScanner::FindUnusedScratchRegister(ir_method, code_ir,
                                                             found_unused);
  }

  // The moves that the slow path adds to copy the parameters back are the
  // agent's code, so their lines don't count.
  std::unordered_set<lir::Instruction*> copy_backs;

  // Slow Path: If no unused registers exist, we manually expand the method's
  // register frame by exactly 1 slot, allocating the absolute highest register
  // index as our scratch register.
  if (!found_unused) {
    scratch_reg = ir_method->code->registers;

    // Dalvik const-loading instructions use an 8-bit register field (vAA).
    // Therefore, we cannot encode constants or block IDs into scratch registers
    // >= 256. If a method is so massive that it exceeds 255 registers, we must
    // safely skip it to prevent assembler crashes.
    if (scratch_reg > 255) {
      Log::W("Method %s has too many registers (%d). Skipping.",
             ir_method->decl->name->c_str(), scratch_reg);
      return false;
    }

    // Expand the registers count by 1 to allocate our new scratch register.
    ir_method->code->registers += 1;
    const dex::u4 ins_count = ir_method->code->ins_count;

    // Because Dalvik requires parameters (arguments) to always reside at the
    // absolute end of the method's register frame, expanding the registers
    // count by 1 shifts all incoming parameters upward in memory by exactly 1
    // slot. We delegate the parameter-shifting relocation (prologue moves) to
    // our modular ParameterShifter class to keep code clean, readable, and
    // highly maintainable.
    if (!ParameterShifter::ShiftParameters(ir_method, code_ir, super_calls,
                                           &copy_backs)) {
      ir_method->code->registers = original_registers;
      return false;
    }

    // If we are inside a constructor and we expanded the register frame, any
    // instructions executing before our copy-back moves (such as the super()
    // delegation call itself) must be adjusted to reference the shifted
    // parameter indices. Stop adjusting after last_super_call.
    if (is_constructor && ins_count > 0) {
      dex::u4 old_param_base = ir_method->code->registers - 1 - ins_count;
      for (auto* instr : code_ir.instructions) {
        if (auto* bytecode = dynamic_cast<lir::Bytecode*>(instr)) {
          for (auto* operand : bytecode->operands) {
            if (auto* vreg = dynamic_cast<lir::VReg*>(operand)) {
              if (vreg->reg >= old_param_base) {
                vreg->reg += 1;
              }
            } else if (auto* vpair = dynamic_cast<lir::VRegPair*>(operand)) {
              if (vpair->base_reg >= old_param_base) {
                vpair->base_reg += 1;
              }
            } else if (auto* vlist = dynamic_cast<lir::VRegList*>(operand)) {
              for (size_t i = 0; i < vlist->registers.size(); ++i) {
                if (vlist->registers[i] >= old_param_base) {
                  vlist->registers[i] += 1;
                }
              }
            } else if (auto* vrange = dynamic_cast<lir::VRegRange*>(operand)) {
              if (vrange->base_reg >= old_param_base) {
                vrange->base_reg += 1;
              }
            }
          }
        }
        if (instr == last_super_call) {
          break;
        }
      }
    }
  }

  // 2. Track line numbers to map instructions to source lines.
  std::unordered_map<lir::Instruction*, int32_t> instr_to_line;
  int32_t current_line = -1;
  if (ir_method->code->debug_info != nullptr) {
    current_line =
        static_cast<int32_t>(ir_method->code->debug_info->line_start);
  }
  // The code before the first line number of the method. Slicer places an
  // annotation of the start line of the debug information before the line
  // numbers, so this code gets the start line, but it has no line.
  std::unordered_set<lir::Instruction*> before_first_line;
  int line_annotations = 0;

  for (auto* instr : code_ir.instructions) {
    if (auto* dbg_annot = dynamic_cast<lir::DbgInfoAnnotation*>(instr)) {
      if (dbg_annot->dbg_opcode == dex::DBG_ADVANCE_LINE &&
          !dbg_annot->operands.empty()) {
        if (auto* line_op =
                dynamic_cast<lir::LineNumber*>(dbg_annot->operands[0])) {
          current_line = static_cast<int32_t>(line_op->line);
          ++line_annotations;
        }
      }
    }
    instr_to_line[instr] = current_line;
    if (line_annotations < 2) {
      before_first_line.insert(instr);
    }
  }

  lir::ControlFlowGraph cfg(&code_ir, /*prune_exception_edges=*/false);

  // Run the coverage filters once over the whole method. Their decisions are
  // consulted below for every block.
  const FilterResult filter_result = SyntheticFilter::Apply(
      filter_context, ir_method, code_ir, cfg.basic_blocks);

  // Use a local structure to hold block metadata until we are certain
  // instrumentation succeeded.
  struct PendingBlock {
    uint32_t id;
    std::vector<std::pair<int32_t, uint32_t>> line_counts;
    uint32_t branch_count;
    std::vector<uint32_t> successor_block_ids;
    const lir::BasicBlock* original_block;
    // Replacement branch targets requested by a filter, or nullptr.
    const std::vector<lir::Instruction*>* replaced_branch_targets;
    // False if all of the block's instructions are ignored by the filters.
    // Filters do not affect probes: such a block is still probed so that
    // branches into it can be observed, but it is not reported.
    bool reported;
    // The lines of this block's nops, moves and check-casts, other than the
    // copy-back moves and ignored instructions.
    std::set<int32_t> uncounted_lines;
  };
  std::vector<PendingBlock> pending_blocks;
  std::unordered_map<lir::Instruction*, uint32_t> instr_to_block_id;
  // The lines that have other instructions, even ignored ones, apart from the
  // ignored code before the first line number.
  std::unordered_set<int32_t> lines_with_code;

  bool has_reported_block = false;
  for (const auto& block : cfg.basic_blocks) {
    lir::Instruction* trace_point = nullptr;

    if (block.region.first == nullptr) continue;

    // Track metadata for this block: map line_number -> instruction_count
    std::map<int32_t, uint32_t> line_instruction_counts;

    // 1. Gather line numbers for this block, skipping instructions ignored by
    // the filters.
    bool has_reported_instruction = false;
    std::set<int32_t> uncounted_lines;
    for (auto* instr = block.region.first; instr != nullptr;
         instr = (instr == block.region.last) ? nullptr : instr->next) {
      if (auto* bytecode = dynamic_cast<lir::Bytecode*>(instr)) {
        auto it = instr_to_line.find(instr);
        int32_t line = (it != instr_to_line.end()) ? it->second : -1;
        if (IsUncounted(bytecode->opcode)) {
          if (line != -1 && copy_backs.count(instr) == 0 &&
              !filter_result.IsIgnored(instr)) {
            uncounted_lines.insert(line);
          }
          continue;
        }
        const bool ignored = filter_result.IsIgnored(instr);
        if (line != -1 && (!ignored || before_first_line.count(instr) == 0)) {
          lines_with_code.insert(line);
        }
        if (ignored) {
          continue;
        }
        has_reported_instruction = true;

        if (line != -1) {
          line_instruction_counts[line]++;
        }
      }
    }

    // 2. Normal trace point finding for standard methods
    for (auto* instr = block.region.first; instr != nullptr;
         instr = (instr == block.region.last) ? nullptr : instr->next) {
      if (auto* bytecode = dynamic_cast<lir::Bytecode*>(instr)) {
        if (!IsUncounted(bytecode->opcode)) {
          trace_point = instr;
          break;
        }
      }
    }

    if (trace_point == nullptr) continue;

    // Safety check: For standard methods, ensure we never inject any coverage
    // probes before Slicer's parameter copy-back prologue. If the trace_point
    // is topologically before our orig_first_instr (i.e. it is one of Slicer's
    // prologue moves), we safely shift the injection target down to
    // orig_first_instr.
    if (orig_first_instr != nullptr) {
      bool is_before_orig = false;
      for (auto* instr : code_ir.instructions) {
        if (instr == orig_first_instr) {
          break;
        }
        if (instr == trace_point) {
          is_before_orig = true;
          break;
        }
      }
      if (is_before_orig) {
        trace_point = orig_first_instr;
      }
    }

    if (trace_point == nullptr) continue;

    // Safety check for constructors: we must NOT inject any coverage probes
    // topologically before or at the super()/this() delegation call. In Dalvik
    // bytecode, super() is frequently NOT the first instruction. During this,
    // the 'this' instance is officially "uninitialized" by the ART Verifier.
    // Performing any virtual/static method calls (like our tracker probes)
    // within this region will trigger a runtime VerifyError. Thus, any blocks
    // occurring at or before the super_call_instr are safely skipped.
    if (is_constructor) {
      bool is_before_or_at_super = false;
      for (auto* instr : code_ir.instructions) {
        if (instr == trace_point) {
          is_before_or_at_super = true;
          break;
        }
        if (instr == last_super_call) {
          break;
        }
      }
      if (is_before_or_at_super) {
        continue;
      }
    }

    // Dalvik requires that OP_MOVE_RESULT_*, OP_MOVE_EXCEPTION, and Slicer's
    // copy-back move instructions immediately follow the instructions that
    // produced them. We cannot safely inject code between them, so we advance
    // the trace point.
    while (auto trace_bytecode = dynamic_cast<lir::Bytecode*>(trace_point)) {
      auto opcode = trace_bytecode->opcode;
      if (opcode == dex::OP_MOVE_16 || opcode == dex::OP_MOVE_OBJECT_16 ||
          opcode == dex::OP_MOVE_WIDE_16 || opcode == dex::OP_MOVE_RESULT ||
          opcode == dex::OP_MOVE_RESULT_WIDE ||
          opcode == dex::OP_MOVE_RESULT_OBJECT ||
          opcode == dex::OP_MOVE_EXCEPTION) {
        trace_point = trace_point->next;
      } else {
        break;
      }
    }

    if (trace_point == nullptr) continue;

    // Determine the branch count for this block using the opcode flags of the
    // last instruction in the block region, unless a filter has overridden it.
    uint32_t branch_count = 1;  // Default for sequential flow.
    const std::vector<lir::Instruction*>* replaced_branch_targets = nullptr;
    if (auto* last_bytecode =
            dynamic_cast<lir::Bytecode*>(block.region.last)) {
      auto flags = dex::GetFlagsFromOpcode(last_bytecode->opcode);
      replaced_branch_targets =
          filter_result.GetReplacedBranches(last_bytecode);
      if (replaced_branch_targets != nullptr) {
        // A filter replaced the branches of this block with an explicit list
        // of targets.
        branch_count = static_cast<uint32_t>(replaced_branch_targets->size());
      } else if ((flags & (dex::kBranch | dex::kSwitch)) &&
                 (filter_result.IsIgnored(last_bytecode) ||
                  filter_result.IsBranchSuppressed(last_bytecode) ||
                  is_default_arguments_constructor)) {
        // Compiler-generated branch: demote to sequential block flow.
        // TODO: Move the is_default_arguments_constructor check into a
        // separate filter for constructors for default arguments, like the
        // lateinit and coroutine filters.
        branch_count = 1;
      } else if (flags & dex::kBranch) {
        if (flags & dex::kContinue) {
          branch_count = 2;  // Conditional branch (e.g., IF_*)
        } else {
          branch_count = 1;  // Unconditional branch (e.g., GOTO)
        }
      } else if (flags & dex::kSwitch) {
        branch_count = SwitchBranchCount(last_bytecode);
      } else if (flags & (dex::kReturn | dex::kThrow)) {
        branch_count = 0;  // Terminal block (no successors)
      }
    }

    // Assign a globally unique block ID only for blocks we are actually
    // instrumenting.
    uint32_t block_id = g_next_block_id.fetch_add(1);

    // Inject: const vX, <block_id>
    auto load_id = code_ir.Alloc<lir::Bytecode>();
    load_id->opcode = dex::OP_CONST;
    load_id->operands.push_back(code_ir.Alloc<lir::VReg>(scratch_reg));
    load_id->operands.push_back(
        code_ir.Alloc<lir::Const32>(static_cast<dex::u4>(block_id)));

    // Inject: invoke-static/range {vX}, CoverageTracker.hit(I)V
    auto call_mark = code_ir.Alloc<lir::Bytecode>();
    call_mark->opcode = dex::OP_INVOKE_STATIC_RANGE;
    call_mark->operands.push_back(
        code_ir.Alloc<lir::VRegRange>(scratch_reg, 1));
    call_mark->operands.push_back(code_ir.Alloc<lir::Method>(
        hit_method_decl, hit_method_decl->orig_index));

    code_ir.instructions.InsertBefore(trace_point, load_id);
    code_ir.instructions.InsertBefore(trace_point, call_mark);
    if (has_reported_instruction) {
      has_reported_block = true;
    }

    // Record the mapping locally.
    PendingBlock pending;
    pending.id = block_id;
    for (const auto& entry : line_instruction_counts) {
      pending.line_counts.push_back(entry);
    }
    pending.branch_count = branch_count;
    pending.original_block = &block;
    pending.replaced_branch_targets = replaced_branch_targets;
    pending.reported = has_reported_instruction;
    pending.uncounted_lines = std::move(uncounted_lines);
    pending_blocks.push_back(std::move(pending));

    // Map each instruction in this block to its assigned block_id for Pass 2 resolution
    for (auto* instr = block.region.first; instr != nullptr;
         instr = (instr == block.region.last) ? nullptr : instr->next) {
      instr_to_block_id[instr] = block_id;
    }
    // The probe is right before the block when the block starts with the code
    // that the probe goes before.
    instr_to_block_id[load_id] = block_id;
    instr_to_block_id[call_mark] = block_id;
  }

  // Nothing left to report: leave the method uninstrumented.
  if (!has_reported_block) {
    ir_method->code->registers = original_registers;
    return false;
  }

  // The build-time report reads the class files, where a line whose dex code is
  // only nops, moves or check-casts usually loads or stores values, so it shows
  // the line. d8 keeps such a line in debug builds, with a nop if needed, for
  // example for a named argument whose value is already in a register. Count it
  // as one instruction of each block that has it, unless the line has other
  // code or it would become the first line of a suspend function or lambda, on
  // which the report drops the branches of the state machine. Elsewhere such a
  // line can be the first line: in the class files it usually has code, where
  // the build-time report starts the method.
  const std::string signature = ir_method->decl->prototype->Signature();
  const bool keeps_first_line =
      IsSuspendFunctionOrLambda(filter_context.class_name, name, signature);
  int32_t first_line = std::numeric_limits<int32_t>::max();
  for (const auto& pb : pending_blocks) {
    if (pb.reported && !pb.line_counts.empty()) {
      first_line = std::min(first_line, pb.line_counts.front().first);
    }
  }
  for (auto& pb : pending_blocks) {
    if (!pb.reported || pb.line_counts.empty()) {
      continue;
    }
    // The report draws the branches of a block on its last line, so make that
    // the line of the branch instruction, where the build-time report draws
    // them. Code on later lines can come before the branch, such as the
    // arguments of the call that an if checks.
    if (pb.branch_count > 1) {
      auto branch_line = instr_to_line.find(pb.original_block->region.last);
      if (branch_line != instr_to_line.end()) {
        auto entry =
            std::find_if(pb.line_counts.begin(), pb.line_counts.end(),
                         [&](const std::pair<int32_t, uint32_t>& line_count) {
                           return line_count.first == branch_line->second;
                         });
        if (entry != pb.line_counts.end()) {
          std::rotate(entry, entry + 1, pb.line_counts.end());
        }
      }
    }
    std::vector<std::pair<int32_t, uint32_t>> added_lines;
    for (int32_t line : pb.uncounted_lines) {
      if (lines_with_code.count(line) == 0 &&
          (!keeps_first_line || line > first_line)) {
        added_lines.emplace_back(line, 1);
      }
    }
    if (added_lines.empty()) {
      continue;
    }
    // The report takes the last line of a block as the line of its branch, so
    // the added lines go before it, and the lines may no longer be sorted.
    auto position =
        pb.branch_count > 1 ? pb.line_counts.end() - 1 : pb.line_counts.end();
    auto added_end = pb.line_counts.insert(position, added_lines.begin(),
                                           added_lines.end()) +
                     added_lines.size();
    std::sort(pb.line_counts.begin(), added_end);
  }

  // Returns the block of `target`, if it has a probe. Slicer leaves a label out
  // of every block when a try block starts right after it, so this goes on to
  // the first bytecode after such a label, which can be the probe of the block.
  auto target_block_id =
      [&instr_to_block_id](
          lir::Instruction* target) -> std::optional<uint32_t> {
    for (auto* instr = target; instr != nullptr; instr = instr->next) {
      auto it = instr_to_block_id.find(instr);
      if (it != instr_to_block_id.end()) {
        return it->second;
      }
      if (dynamic_cast<lir::Bytecode*>(instr) != nullptr) {
        return std::nullopt;
      }
    }
    return std::nullopt;
  };

  // Pass 2: Resolve successor block IDs for each pending block in the control flow graph
  for (size_t i = 0; i < pending_blocks.size(); ++i) {
    auto& pb = pending_blocks[i];
    const auto& block = *pb.original_block;
    std::vector<uint32_t> successor_ids;

    // Helper lambda to push the next sequential block ID as a successor
    auto push_sequential_successor = [&]() {
      if (i + 1 < pending_blocks.size()) {
        successor_ids.push_back(pending_blocks[i + 1].id);
      }
    };

    if (pb.replaced_branch_targets != nullptr) {
      // A filter replaced this block's branches: the successors are exactly
      // the blocks containing the replacement targets.
      for (auto* target : *pb.replaced_branch_targets) {
        if (std::optional<uint32_t> id = target_block_id(target)) {
          successor_ids.push_back(*id);
        }
      }
    } else if (auto* last_bytecode =
                   dynamic_cast<lir::Bytecode*>(block.region.last)) {
      auto flags = dex::GetFlagsFromOpcode(last_bytecode->opcode);
      if (flags & dex::kBranch) {
        // Unconditional or conditional branches/jumps
        for (auto* operand : last_bytecode->operands) {
          if (auto* code_loc = dynamic_cast<lir::CodeLocation*>(operand)) {
            if (auto* label = code_loc->label) {
              if (std::optional<uint32_t> id = target_block_id(label)) {
                successor_ids.push_back(*id);
              }
            }
          }
        }
        // Conditional branch also continues to next block sequentially
        if (flags & dex::kContinue) {
          push_sequential_successor();
        }
      } else if (flags & dex::kSwitch) {
        // Switch targets from switch table payload
        if (last_bytecode->operands.size() >= 2) {
          if (auto* code_loc = dynamic_cast<lir::CodeLocation*>(last_bytecode->operands[1])) {
            if (auto* label = code_loc->label) {
              if (auto* payload = label->next) {
                if (auto* packed_payload = dynamic_cast<lir::PackedSwitchPayload*>(payload)) {
                  for (auto* target : packed_payload->targets) {
                    if (std::optional<uint32_t> id = target_block_id(target)) {
                      successor_ids.push_back(*id);
                    }
                  }
                } else if (auto* sparse_payload = dynamic_cast<lir::SparseSwitchPayload*>(payload)) {
                  for (const auto& switch_case : sparse_payload->switch_cases) {
                    if (std::optional<uint32_t> id =
                            target_block_id(switch_case.target)) {
                      successor_ids.push_back(*id);
                    }
                  }
                }
              }
            }
          }
        }
        // Switch also continues on default fallback
        push_sequential_successor();
      } else if (!(flags & (dex::kReturn | dex::kThrow))) {
        // Standard sequential flow
        push_sequential_successor();
      }
    } else {
      // Non-bytecode sequential flow
      push_sequential_successor();
    }

    // Deduplicate successor block IDs
    std::sort(successor_ids.begin(), successor_ids.end());
    successor_ids.erase(std::unique(successor_ids.begin(), successor_ids.end()), successor_ids.end());
    pb.successor_block_ids = std::move(successor_ids);
  }

  // Instrumentation succeeded. Commit metadata to the collector.
  auto* method_meta = MetadataCollector::Instance().AddMethod(
      class_meta, ir_method->decl->name->c_str(), signature.c_str());

  for (const auto& pb : pending_blocks) {
    if (!pb.reported) {
      continue;
    }
    MetadataCollector::Instance().AddBlock(method_meta, pb.id, pb.line_counts,
                                           pb.branch_count, pb.successor_block_ids);
  }

  code_ir.Assemble();
  return true;
}

bool Instrumenter::ShouldInstrument(jobject loader, const char* name,
                                    jclass klass) const {
  if (name == nullptr) {
    return false;
  }

  // Check if the class is already instrumented.
  if (klass != nullptr) {
    jlong tag = 0;
    jvmti_->GetTag(klass, &tag);
    if (tag == kInstrumentedTag) {
      return false;
    }
  }

  // Don't instrument classes loaded by the bootstrap class loader (eg. OS
  // classes).
  if (loader == nullptr) {
    return false;
  }

  return MatchesInclusionFilter(name);
}

bool Instrumenter::MatchesInclusionFilter(std::string_view class_name) const {
  // Explicitly skip our own runtime tracker to avoid infinite recursion.
  if (class_name == "com/android/tools/coverage/CoverageTracker") {
    return false;
  }

  // The class list has exactly the classes that the module compiles, so it
  // needs no name rule: the classes that d8 creates, such as
  // `Foo$$ExternalSyntheticLambda0`, are never in it. Below API 24, d8 moves
  // the default, static and private methods of an interface `Foo` to the
  // companion class `Foo$-CC`, which matches when `Foo` does, as it does with
  // the prefix.
  if (inclusion_list_.has_value()) {
    if (inclusion_list_->Contains(class_name)) {
      return true;
    }
    constexpr std::string_view kCompanionSuffix = "$-CC";
    if (class_name.size() <= kCompanionSuffix.size() ||
        class_name.substr(class_name.size() - kCompanionSuffix.size()) !=
            kCompanionSuffix) {
      return false;
    }
    class_name.remove_suffix(kCompanionSuffix.size());
    return inclusion_list_->Contains(class_name);
  }

  // Skip synthetic compiler-generated classes.
  if (IsSyntheticOrCompilerGenerated(class_name)) {
    return false;
  }

  if (inclusion_prefix_.empty()) {
    return false;
  }

  bool prefix_match = false;
  std::string_view inc_prefix(inclusion_prefix_);
  if (class_name.size() >= inc_prefix.size() &&
      class_name.rfind(inc_prefix, 0) == 0) {
    if (class_name.size() > inc_prefix.size() && inc_prefix.back() != '/' &&
        inc_prefix.back() != '$') {
      char next_char = class_name[inc_prefix.size()];
      if (next_char != '/' && next_char != '$') {
        return false;
      }
    }
    prefix_match = true;
  }

  return prefix_match;
}

bool Instrumenter::HasInclusionFilter() const {
  return inclusion_list_.has_value() || !inclusion_prefix_.empty();
}

void Instrumenter::RetransformLoadedClasses(JNIEnv* jni) {
  if (!HasInclusionFilter()) {
    return;
  }

  jint class_count = 0;
  jclass* classes = nullptr;
  jvmtiError error = jvmti_->GetLoadedClasses(&class_count, &classes);
  if (error != JVMTI_ERROR_NONE) {
    Log::E("Error: GetLoadedClasses failed. Error code: %d", error);
    return;
  }

  std::vector<jclass> classes_to_retransform;
  for (jint i = 0; i < class_count; ++i) {
    jclass klass = classes[i];
    char* signature = nullptr;
    error = jvmti_->GetClassSignature(klass, &signature, nullptr);
    if (error == JVMTI_ERROR_NONE && signature != nullptr) {
      std::string_view class_name(signature);
      if (class_name.front() == 'L' && class_name.back() == ';') {
        class_name = class_name.substr(1, class_name.size() - 2);
      }
      jobject loader = nullptr;
      jvmti_->GetClassLoader(klass, &loader);
      if (ShouldInstrument(loader, std::string(class_name).c_str(), klass)) {
        jboolean modifiable = JNI_FALSE;
        jvmti_->IsModifiableClass(klass, &modifiable);
        if (modifiable) {
          // Use GlobalRef to avoid exceeding JNI local reference limits
          // (typically 512).
          classes_to_retransform.push_back(
              reinterpret_cast<jclass>(jni->NewGlobalRef(klass)));
        }
      }
      if (loader != nullptr) {
        jni->DeleteLocalRef(loader);
      }
      jvmti_->Deallocate(reinterpret_cast<unsigned char*>(signature));
    }
    jni->DeleteLocalRef(klass);
  }

  if (!classes_to_retransform.empty()) {
    Log::I("Retransforming %zu loaded classes...",
           classes_to_retransform.size());
    for (jclass klass : classes_to_retransform) {
      jvmtiError err = jvmti_->RetransformClasses(1, &klass);
      if (err != JVMTI_ERROR_NONE) {
        // Safe to log warning and proceed to the next class
        Log::W("Retransformation failed for class (error: %d). Skipping.", err);
      }
      // Release JNI global reference for the class after retransformation
      jni->DeleteGlobalRef(klass);
    }
  }

  jvmti_->Deallocate(reinterpret_cast<unsigned char*>(classes));
}

}  // namespace coverage
