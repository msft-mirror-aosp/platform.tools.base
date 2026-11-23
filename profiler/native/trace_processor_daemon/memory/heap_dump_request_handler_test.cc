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

#include "heap_dump_request_handler.h"

#include <gtest/gtest.h>

#include <set>
#include <string>
#include <unordered_map>

#include "perfetto/trace_processor/basic_types.h"
#include "perfetto/trace_processor/read_trace.h"
#include "perfetto/trace_processor/trace_processor.h"

namespace profiler {
namespace perfetto {
namespace {

using ::perfetto::trace_processor::Config;
using ::perfetto::trace_processor::ReadTrace;
using ::perfetto::trace_processor::TraceProcessor;

const std::string HPROF_PATH(
    "tools/base/profiler/native/trace_processor_daemon/testdata/"
    "bitmap-duplicates.hprof");

const std::string PERFETTO_JAVA_HEAP_DUMP_PATH(
    "tools/base/profiler/native/trace_processor_daemon/testdata/"
    "profilertester.perfetto-java-heap-dump");

// A Perfetto heap graph of ProfilerTester built with R8, recorded with the
// config Android Studio uses, then bundled by traceconv with the app's classes
// from the R8 mapping, as Android Studio does before opening it. Gzipped to
// keep it small.
const std::string DEOBFUSCATED_JAVA_HEAP_DUMP_PATH(
    "tools/base/profiler/native/trace_processor_daemon/testdata/"
    "deobfuscated.perfetto-java-heap-dump.gz");

std::unique_ptr<TraceProcessor> LoadTrace(const std::string& trace_path) {
  Config config;
  config.ingest_ftrace_in_raw_table = false;
  auto tp = TraceProcessor::CreateInstance(config);
  auto read_status = ReadTrace(tp.get(), trace_path.c_str(), [](uint64_t) {});
  EXPECT_TRUE(read_status.ok());
  return tp;
}

// Validates that heap dump events and aggregated class overviews are populated
// correctly from an HPROF file.
TEST(HeapDumpRequestHandlerTest, TestPopulateEvents) {
  auto tp = LoadTrace(HPROF_PATH);
  HeapDumpRequestHandler handler{tp.get()};
  proto::HeapDumpResult result;
  EXPECT_FALSE(handler.PopulateEvents(&result).has_value());

  EXPECT_GT(result.class_overview_size(), 0);

  bool found_bitmap = false;
  for (const auto& class_overview : result.class_overview()) {
    if (class_overview.class_name() == "android.graphics.Bitmap" &&
        class_overview.heap_name() == "app") {
      found_bitmap = true;
      EXPECT_EQ(class_overview.instance_count(), 4);
      EXPECT_GT(class_overview.shallow_size(), 0);
      EXPECT_GT(class_overview.retained_size(), 0);
      break;
    }
  }
  EXPECT_TRUE(found_bitmap);

  EXPECT_GT(result.heap_overview_size(), 0);
  bool found_app_heap = false;
  for (const auto& heap_overview : result.heap_overview()) {
    if (heap_overview.heap_name() == "app") {
      found_app_heap = true;
      EXPECT_GT(heap_overview.retained_native_size(), 0);
      EXPECT_GT(heap_overview.retained_size(), 0);
      break;
    }
  }
  EXPECT_TRUE(found_app_heap);
}

// Validates that instance querying with sorting and pagination works correctly.
TEST(HeapDumpRequestHandlerTest, TestPopulateInstances) {
  auto tp = LoadTrace(HPROF_PATH);
  HeapDumpRequestHandler handler{tp.get()};

  proto::HeapDumpResult events_result;
  EXPECT_FALSE(handler.PopulateEvents(&events_result).has_value());

  proto::QueryParameters::HeapDumpInstancesParameters request;
  request.add_class_names("android.graphics.Bitmap");
  request.set_heap_name("app");
  request.set_sort_attribute(proto::QueryParameters::SORT_RETAINED_SIZE);
  request.set_sort_descending(true);

  proto::HeapDumpInstancesResult result;
  EXPECT_FALSE(handler.PopulateInstances(request, &result).has_value());

  EXPECT_EQ(result.instance_size(), 4);

  // Verify descending sort order by retained size
  for (int i = 0; i < result.instance_size() - 1; ++i) {
    EXPECT_GE(result.instance(i).retained_size(),
              result.instance(i + 1).retained_size());
  }
}

// Validates primitive scalar fields resolution for an instance.
TEST(HeapDumpRequestHandlerTest, TestPopulatePrimitiveFields) {
  auto tp = LoadTrace(HPROF_PATH);
  HeapDumpRequestHandler handler{tp.get()};

  proto::HeapDumpResult events_result;
  EXPECT_FALSE(handler.PopulateEvents(&events_result).has_value());

  // First fetch an instance ID for android.graphics.Bitmap (largest by retained
  // size is 800x800)
  proto::QueryParameters::HeapDumpInstancesParameters instances_request;
  instances_request.add_class_names("android.graphics.Bitmap");
  instances_request.set_heap_name("app");
  instances_request.set_sort_attribute(
      proto::QueryParameters::SORT_RETAINED_NATIVE_SIZE);
  instances_request.set_sort_descending(true);

  proto::HeapDumpInstancesResult instances_result;
  EXPECT_FALSE(
      handler.PopulateInstances(instances_request, &instances_result)
          .has_value());
  ASSERT_GT(instances_result.instance_size(), 0);

  int64_t bitmap_id = instances_result.instance(0).id();

  // Query primitive fields for the bitmap instance
  proto::QueryParameters::GetPrimitiveFieldsParameters fields_request;
  fields_request.add_instance_ids(bitmap_id);

  proto::GetPrimitiveFieldsResult fields_result;
  EXPECT_FALSE(
      handler.PopulatePrimitiveFields(fields_request, &fields_result)
          .has_value());

  ASSERT_EQ(fields_result.instances_size(), 1);
  const auto& instance_fields = fields_result.instances(0);
  EXPECT_EQ(instance_fields.instance_id(), bitmap_id);
  EXPECT_GT(instance_fields.field_size(), 0);

  bool found_height = false;
  bool found_width = false;
  for (const auto& field : instance_fields.field()) {
    if (field.name().find(".mHeight") != std::string::npos) {
      found_height = true;
      EXPECT_EQ(field.value(), "800");
    } else if (field.name().find(".mWidth") != std::string::npos) {
      found_width = true;
      EXPECT_EQ(field.value(), "800");
    }
  }
  EXPECT_TRUE(found_height);
  EXPECT_TRUE(found_width);
}

// Validates reference tree chain querying (forward and reverse references).
TEST(HeapDumpRequestHandlerTest, TestPopulateReferences) {
  auto tp = LoadTrace(HPROF_PATH);
  HeapDumpRequestHandler handler{tp.get()};

  proto::HeapDumpResult events_result;
  EXPECT_FALSE(handler.PopulateEvents(&events_result).has_value());

  // Fetch an instance ID for android.graphics.Bitmap
  proto::QueryParameters::HeapDumpInstancesParameters instances_request;
  instances_request.add_class_names("android.graphics.Bitmap");
  instances_request.set_heap_name("app");

  proto::HeapDumpInstancesResult instances_result;
  EXPECT_FALSE(
      handler.PopulateInstances(instances_request, &instances_result)
          .has_value());
  ASSERT_GT(instances_result.instance_size(), 0);

  int64_t bitmap_id = instances_result.instance(0).id();

  // Query references for the bitmap instance
  proto::QueryParameters::GetReferencesParameters refs_request;
  refs_request.add_instance_ids(bitmap_id);
  refs_request.set_fetch_forward(true);
  refs_request.set_fetch_reverse(true);

  proto::GetReferencesResult refs_result;
  EXPECT_FALSE(
      handler.PopulateReferences(refs_request, &refs_result).has_value());

  EXPECT_GT(refs_result.reference_size(), 0);

  bool found_klass_ref = false;
  bool found_drawcanvas_ref = false;
  for (const auto& ref : refs_result.reference()) {
    if (ref.owner_id() == bitmap_id &&
        ref.field_name().find("shadow$_klass_") != std::string::npos) {
      found_klass_ref = true;
      EXPECT_GT(ref.owned_id(), 0);
    }
    if (ref.owned_id() == bitmap_id &&
        ref.field_name().find("testBitmap1") != std::string::npos) {
      found_drawcanvas_ref = true;
      EXPECT_GT(ref.owner_id(), 0);
    }
  }
  EXPECT_TRUE(found_klass_ref);
  EXPECT_TRUE(found_drawcanvas_ref);
}

// Validates that class and reference field names read as in the source when an
// R8 heap graph is bundled with the app's R8 mapping. R8 renamed
// AudioTaskCategory to d.c, and its field mTasks to b.
TEST(HeapDumpRequestHandlerTest, TestDeobfuscatedNames) {
  const std::string class_name =
      "android.com.java.profilertester.taskcategory.AudioTaskCategory";
  auto tp = LoadTrace(DEOBFUSCATED_JAVA_HEAP_DUMP_PATH);
  HeapDumpRequestHandler handler{tp.get()};

  proto::HeapDumpResult events_result;
  EXPECT_FALSE(handler.PopulateEvents(&events_result).has_value());
  bool found_class = false;
  for (const auto& class_overview : events_result.class_overview()) {
    EXPECT_NE(class_overview.class_name(), "d.c");
    if (class_overview.class_name() == class_name) {
      found_class = true;
    }
  }
  EXPECT_TRUE(found_class);

  proto::QueryParameters::HeapDumpInstancesParameters instances_request;
  instances_request.add_class_names(class_name);
  instances_request.set_heap_name("app");
  proto::HeapDumpInstancesResult instances_result;
  EXPECT_FALSE(
      handler.PopulateInstances(instances_request, &instances_result)
          .has_value());
  ASSERT_GT(instances_result.instance_size(), 0);

  proto::QueryParameters::GetReferencesParameters refs_request;
  refs_request.add_instance_ids(instances_result.instance(0).id());
  refs_request.set_fetch_forward(true);
  proto::GetReferencesResult refs_result;
  EXPECT_FALSE(
      handler.PopulateReferences(refs_request, &refs_result).has_value());

  bool found_field = false;
  for (const auto& ref : refs_result.reference()) {
    EXPECT_NE(ref.field_name(), "d.c.b");
    if (ref.field_name() == class_name + ".mTasks") {
      found_field = true;
    }
  }
  EXPECT_TRUE(found_field);
}

// Capture format under test, and whether that format is expected to contain
// edges the importer leaves unnamed.
struct ReferenceFormatParam {
  std::string trace_path;
  std::string name;
  bool has_unnamed_edges;
};

class HeapDumpReferenceFormatTest
    : public testing::TestWithParam<ReferenceFormatParam> {};

// Validates that array_index identifies unnamed array elements and is -1 for
// named fields, in every supported capture format, and that both query
// directions agree on an element's slot.
TEST_P(HeapDumpReferenceFormatTest,
       TestArrayIndexAccompaniesUnnamedReferences) {
  const ReferenceFormatParam& param = GetParam();
  auto tp = LoadTrace(param.trace_path);
  HeapDumpRequestHandler handler{tp.get()};

  proto::HeapDumpResult events_result;
  EXPECT_FALSE(handler.PopulateEvents(&events_result).has_value());

  // Sample the largest instances, which is enough to cover arrays in both
  // formats.
  proto::QueryParameters::HeapDumpInstancesParameters instances_request;
  instances_request.set_limit(2000);
  instances_request.set_sort_descending(true);

  proto::HeapDumpInstancesResult instances_result;
  EXPECT_FALSE(
      handler.PopulateInstances(instances_request, &instances_result)
          .has_value());
  ASSERT_GT(instances_result.instance_size(), 0);

  proto::QueryParameters::GetReferencesParameters refs_request;
  for (const auto& instance : instances_result.instance()) {
    refs_request.add_instance_ids(instance.id());
  }
  refs_request.set_fetch_forward(true);

  proto::GetReferencesResult refs_result;
  EXPECT_FALSE(
      handler.PopulateReferences(refs_request, &refs_result).has_value());
  ASSERT_GT(refs_result.reference_size(), 0);

  int unnamed_edge_count = 0;
  std::unordered_map<int64_t, std::set<int64_t>> indices_by_owner;
  for (const auto& ref : refs_result.reference()) {
    if (ref.field_name().empty()) {
      unnamed_edge_count++;
      EXPECT_GE(ref.array_index(), 0)
          << "unnamed edge owned by " << ref.owner_id() << " has no index";
      // Two elements of the same array must never claim the same slot.
      EXPECT_TRUE(
          indices_by_owner[ref.owner_id()].insert(ref.array_index()).second)
          << "index " << ref.array_index() << " repeats for owner "
          << ref.owner_id();
    } else {
      EXPECT_EQ(ref.array_index(), -1)
          << "named edge '" << ref.field_name() << "' reports an array index";
    }
  }

  if (param.has_unnamed_edges) {
    EXPECT_GT(unnamed_edge_count, 0);
  }

  // The reverse query selects on the owned object rather than the owner, so it
  // returns a subset of each owner's edges. Every slot it reports must still
  // be one the forward query reported for that owner.
  refs_request.set_fetch_forward(false);
  refs_request.set_fetch_reverse(true);

  proto::GetReferencesResult reverse_result;
  EXPECT_FALSE(
      handler.PopulateReferences(refs_request, &reverse_result).has_value());
  ASSERT_GT(reverse_result.reference_size(), 0);

  int cross_checked_count = 0;
  for (const auto& ref : reverse_result.reference()) {
    if (!ref.field_name().empty()) {
      EXPECT_EQ(ref.array_index(), -1)
          << "named edge '" << ref.field_name() << "' reports an array index";
      continue;
    }
    EXPECT_GE(ref.array_index(), 0)
        << "unnamed edge owned by " << ref.owner_id() << " has no index";
    auto owner = indices_by_owner.find(ref.owner_id());
    if (owner == indices_by_owner.end()) continue;
    EXPECT_GT(owner->second.count(ref.array_index()), 0u)
        << "reverse query reports slot " << ref.array_index() << " for owner "
        << ref.owner_id() << ", which the forward query never reported";
    cross_checked_count++;
  }

  if (param.has_unnamed_edges) {
    EXPECT_GT(cross_checked_count, 0);
  }
}

INSTANTIATE_TEST_SUITE_P(
    CaptureFormats, HeapDumpReferenceFormatTest,
    testing::Values(ReferenceFormatParam{HPROF_PATH, "ArtHprof", false},
                    ReferenceFormatParam{PERFETTO_JAVA_HEAP_DUMP_PATH,
                                         "PerfettoJavaHeapDump", true}),
    [](const testing::TestParamInfo<ReferenceFormatParam>& info) {
      return info.param.name;
    });

TEST(HeapDumpRequestHandlerTest, TestEscapeSqlString) {
  // 1. Happy case: clean strings pass through with identical contents and size
  std::string clean = "android.graphics.Bitmap";
  EXPECT_EQ(EscapeSqlString(clean), "android.graphics.Bitmap");
  EXPECT_EQ(EscapeSqlString("app"), "app");

  // 2. Single quote escaping: ' -> ''
  EXPECT_EQ(EscapeSqlString("foo'bar"), "foo''bar");
  EXPECT_EQ(EscapeSqlString("'start"), "''start");
  EXPECT_EQ(EscapeSqlString("end'"), "end''");

  // 3. Null byte stripping: embedded '\0' bytes are removed
  std::string with_null("foo\0bar", 7);
  EXPECT_EQ(EscapeSqlString(with_null), "foobar");
  EXPECT_EQ(EscapeSqlString(with_null).size(), 6);
}

// Validates that PopulateInstances loads the dominator tree module on demand
// without requiring PopulateEvents to run first, and that repeated calls are
// idempotent.
TEST(HeapDumpRequestHandlerTest, TestPopulateInstancesWithoutPopulateEvents) {
  auto tp = LoadTrace(HPROF_PATH);
  HeapDumpRequestHandler handler{tp.get()};

  proto::QueryParameters::HeapDumpInstancesParameters request;
  request.add_class_names("android.graphics.Bitmap");
  request.set_heap_name("app");
  request.set_limit(10);
  request.set_sort_attribute(proto::QueryParameters::SORT_RETAINED_SIZE);
  request.set_sort_descending(true);

  proto::HeapDumpInstancesResult first_result;
  EXPECT_FALSE(handler.PopulateInstances(request, &first_result).has_value());
  ASSERT_GT(first_result.instance_size(), 0);
  EXPECT_GT(first_result.instance(0).retained_size(), 0);

  // Subsequent call relies on Perfetto's idempotent module include and returns
  // identical rows.
  proto::HeapDumpInstancesResult second_result;
  EXPECT_FALSE(handler.PopulateInstances(request, &second_result).has_value());
  ASSERT_EQ(second_result.instance_size(), first_result.instance_size());
  for (int i = 0; i < first_result.instance_size(); ++i) {
    EXPECT_EQ(second_result.instance(i).id(), first_result.instance(i).id());
    EXPECT_EQ(second_result.instance(i).retained_size(),
              first_result.instance(i).retained_size());
  }
}

}  // namespace
}  // namespace perfetto
}  // namespace profiler
