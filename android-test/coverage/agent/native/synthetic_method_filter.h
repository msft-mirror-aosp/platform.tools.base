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

#ifndef COVERAGE_AGENT_SYNTHETIC_METHOD_FILTER_H_
#define COVERAGE_AGENT_SYNTHETIC_METHOD_FILTER_H_

#include "tools/base/android-test/coverage/agent/native/filter_interface.h"

namespace coverage {

/**
 * Filters the synthetic methods of classes without kotlin.Metadata, such as the
 * methods that D8 adds to the classes that implement interfaces whose default
 * methods it desugars. It keeps the bodies of lambdas, which javac names
 * lambda$... and Scala $anonfun$..., and the synthetic methods of the companion
 * classes to which D8 moves the code of those interfaces, except the accessors
 * $r8$lambda$... through which D8 calls the bodies of lambdas there.
 */
class SyntheticMethodFilter : public IFilter {
 public:
  void Filter(const FilterContext& context, ir::EncodedMethod* ir_method,
              lir::CodeIr& code_ir, FilterOutput& output) override;
};

}  // namespace coverage

#endif  // COVERAGE_AGENT_SYNTHETIC_METHOD_FILTER_H_
