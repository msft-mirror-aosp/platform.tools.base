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

#ifndef COVERAGE_AGENT_SWITCH_DEFAULT_GOTO_FILTER_H_
#define COVERAGE_AGENT_SWITCH_DEFAULT_GOTO_FILTER_H_

#include "tools/base/android-test/coverage/agent/native/filter_interface.h"

namespace coverage {

/**
 * Filters the goto that D8 puts right after a switch to go to its default
 * code, when that code doesn't follow the switch. The class files have no such
 * instruction: their switches jump to the default code themselves. D8 gives
 * the goto the line of the switch. A goto with a line of its own is kept, and
 * so is a goto that a label precedes, since cases or other jumps go there too:
 * it can be the break of a case. That also keeps the goto when D8 sends the
 * cases that go to the default there, as it does for the holes of a packed
 * switch. A default whose only code is a goto on the line of the switch, such
 * as `default: break;` before other cases on that line, looks the same as
 * D8's goto, so its goto is filtered too.
 */
class SwitchDefaultGotoFilter : public IFilter {
 public:
  void Filter(const FilterContext& context, ir::EncodedMethod* ir_method,
              lir::CodeIr& code_ir, FilterOutput& output) override;
};

}  // namespace coverage

#endif  // COVERAGE_AGENT_SWITCH_DEFAULT_GOTO_FILTER_H_
