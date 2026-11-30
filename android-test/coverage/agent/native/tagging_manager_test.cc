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

#include "tools/base/android-test/coverage/agent/native/tagging_manager.h"

#include <jni.h>
#include <jvmti.h>

#include <cstring>
#include <string>
#include <type_traits>

#include <gtest/gtest.h>

namespace coverage {
namespace {

// A jvmtiEnv whose jvmtiInterface_1 table has stubs for the functions that
// TaggingManager calls. GetClassSignature reports `signature` for any class,
// or fails with `get_class_signature_error` if it is set, and SetTag records
// its arguments.
struct FakeJvmtiEnv : jvmtiEnv {
  FakeJvmtiEnv();
  FakeJvmtiEnv(const FakeJvmtiEnv&) = delete;
  FakeJvmtiEnv& operator=(const FakeJvmtiEnv&) = delete;

  std::string signature;
  jvmtiError get_class_signature_error = JVMTI_ERROR_NONE;
  int set_tag_calls = 0;
  jobject tagged_object = nullptr;
  jlong tag = 0;
  jvmtiInterface_1 table = {};
};

jvmtiError JNICALL FakeGetClassSignature(jvmtiEnv* env, jclass /*klass*/,
                                         char** signature_ptr,
                                         char** generic_ptr) {
  const FakeJvmtiEnv& fake = *static_cast<FakeJvmtiEnv*>(env);
  if (fake.get_class_signature_error != JVMTI_ERROR_NONE) {
    return fake.get_class_signature_error;
  }
  *signature_ptr = new char[fake.signature.size() + 1];
  std::memcpy(*signature_ptr, fake.signature.c_str(),
              fake.signature.size() + 1);
  if (generic_ptr != nullptr) {
    *generic_ptr = nullptr;
  }
  return JVMTI_ERROR_NONE;
}

jvmtiError JNICALL FakeDeallocate(jvmtiEnv* /*env*/, unsigned char* mem) {
  delete[] reinterpret_cast<char*>(mem);
  return JVMTI_ERROR_NONE;
}

jvmtiError JNICALL FakeSetTag(jvmtiEnv* env, jobject object, jlong tag) {
  FakeJvmtiEnv& fake = *static_cast<FakeJvmtiEnv*>(env);
  ++fake.set_tag_calls;
  fake.tagged_object = object;
  fake.tag = tag;
  return JVMTI_ERROR_NONE;
}

FakeJvmtiEnv::FakeJvmtiEnv() {
  table.GetClassSignature = &FakeGetClassSignature;
  table.Deallocate = &FakeDeallocate;
  table.SetTag = &FakeSetTag;
  functions = &table;
}

// Returns a non-null class reference. FakeJvmtiEnv never dereferences it.
jclass FakeClass() {
  static std::remove_pointer_t<jclass> class_object;
  return &class_object;
}

// TaggingManager is a process-wide singleton, so each test uses class
// descriptors that no other test uses.

TEST(TaggingManagerTest, TrackClassTracksOnlyThatClass) {
  TaggingManager& manager = TaggingManager::Instance();

  manager.TrackClass("Lcom/example/tagging/Tracked;");

  EXPECT_TRUE(
      manager.IsClassTrackedForTesting("Lcom/example/tagging/Tracked;"));
  EXPECT_FALSE(
      manager.IsClassTrackedForTesting("Lcom/example/tagging/NeverTracked;"));
}

TEST(TaggingManagerTest, NullClassLeavesClassTracked) {
  static constexpr char kDescriptor[] = "Lcom/example/tagging/NullClass;";
  TaggingManager& manager = TaggingManager::Instance();
  manager.TrackClass(kDescriptor);
  FakeJvmtiEnv jvmti;
  jvmti.signature = kDescriptor;

  manager.TagClassIfTracked(&jvmti, /*jni=*/nullptr, /*klass=*/nullptr);

  EXPECT_EQ(jvmti.set_tag_calls, 0);
  EXPECT_TRUE(manager.IsClassTrackedForTesting(kDescriptor));
}

TEST(TaggingManagerTest, NullJvmtiLeavesClassTracked) {
  static constexpr char kDescriptor[] = "Lcom/example/tagging/NullJvmti;";
  TaggingManager& manager = TaggingManager::Instance();
  manager.TrackClass(kDescriptor);

  manager.TagClassIfTracked(/*jvmti=*/nullptr, /*jni=*/nullptr, FakeClass());

  EXPECT_TRUE(manager.IsClassTrackedForTesting(kDescriptor));
}

TEST(TaggingManagerTest, TagsTrackedClassAndStopsTrackingIt) {
  static constexpr char kDescriptor[] = "Lcom/example/tagging/Tagged;";
  TaggingManager& manager = TaggingManager::Instance();
  manager.TrackClass(kDescriptor);
  FakeJvmtiEnv jvmti;
  jvmti.signature = kDescriptor;
  jclass klass = FakeClass();

  manager.TagClassIfTracked(&jvmti, /*jni=*/nullptr, klass);

  EXPECT_EQ(jvmti.set_tag_calls, 1);
  EXPECT_EQ(jvmti.tagged_object, klass);
  EXPECT_EQ(jvmti.tag, TaggingManager::kInstrumentedTag);
  EXPECT_FALSE(manager.IsClassTrackedForTesting(kDescriptor));
}

TEST(TaggingManagerTest, DoesNotTagUntrackedClass) {
  FakeJvmtiEnv jvmti;
  jvmti.signature = "Lcom/example/tagging/Untracked;";

  TaggingManager::Instance().TagClassIfTracked(&jvmti, /*jni=*/nullptr,
                                               FakeClass());

  EXPECT_EQ(jvmti.set_tag_calls, 0);
}

TEST(TaggingManagerTest, GetClassSignatureFailureLeavesClassTracked) {
  static constexpr char kDescriptor[] = "Lcom/example/tagging/NoSignature;";
  TaggingManager& manager = TaggingManager::Instance();
  manager.TrackClass(kDescriptor);
  FakeJvmtiEnv jvmti;
  jvmti.signature = kDescriptor;
  jvmti.get_class_signature_error = JVMTI_ERROR_INVALID_CLASS;

  manager.TagClassIfTracked(&jvmti, /*jni=*/nullptr, FakeClass());

  EXPECT_EQ(jvmti.set_tag_calls, 0);
  EXPECT_TRUE(manager.IsClassTrackedForTesting(kDescriptor));
}

}  // namespace
}  // namespace coverage
