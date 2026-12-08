/*
 * Copyright (C) 2019 The Android Open Source Project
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

// Define this to NOP, in order to bypass custom code in our gtest
// that overrides the temp dir logic to work in Android devices.
// This doesn't work in Windows, as it can't find the constants for
// the access() call.
// See b/147797511#9 for context and more info.
// #define GTEST_INCLUDE_GTEST_INTERNAL_CUSTOM_GTEST_H_ ((void)0)

#include "trace_processor_service.h"

#include <grpc++/grpc++.h>
#include <gtest/gtest.h>
#include <zlib.h>

#include <algorithm>
#include <cstdio>
#include <fstream>
#include <iterator>
#include <mutex>
#include <string>
#include <thread>
#include <utility>
#include <vector>

namespace profiler {
namespace perfetto {

class TraceProcessorServiceTestPeer {
 public:
  static bool ExecuteSql(TraceProcessorServiceImpl* svc,
                         const std::string& sql) {
    if (svc == nullptr) return false;
    std::lock_guard lock(svc->tp_mutex);
    if (svc->tp_ == nullptr) return false;
    auto it = svc->tp_->ExecuteQuery(sql);
    while (it.Next()) {
    }
    return it.Status().ok();
  }
};

namespace {

const std::string TESTDATA_DIR(
    "tools/base/profiler/native/trace_processor_daemon/testdata/");

TEST(TraceProcessorServiceImplTest, LoadTraceNoTraceId) {
  TraceProcessorServiceImpl svc;

  proto::LoadTraceRequest request;
  request.set_trace_path(TESTDATA_DIR + "tank.trace");

  proto::LoadTraceResponse response;

  const grpc::Status rs = svc.LoadTrace(nullptr, &request, &response);
  EXPECT_TRUE(rs.ok());
  EXPECT_FALSE(response.ok());
  EXPECT_EQ(response.error(), "Invalid Trace ID.");
}

TEST(TraceProcessorServiceImplTest, LoadTraceNoTracePath) {
  TraceProcessorServiceImpl svc;

  proto::LoadTraceRequest request;
  request.set_trace_id(42);

  proto::LoadTraceResponse response;

  const grpc::Status rs = svc.LoadTrace(nullptr, &request, &response);
  EXPECT_TRUE(rs.ok());
  EXPECT_FALSE(response.ok());
  EXPECT_EQ(response.error(), "Empty Trace Path.");
}

TEST(TraceProcessorServiceImplTest, LoadTrace) {
  TraceProcessorServiceImpl svc;

  proto::LoadTraceRequest request;
  request.set_trace_id(42);
  request.set_trace_path(TESTDATA_DIR + "tank.trace");

  proto::LoadTraceResponse response;

  const grpc::Status rs = svc.LoadTrace(nullptr, &request, &response);
  EXPECT_TRUE(rs.ok());
  EXPECT_TRUE(response.ok());
  EXPECT_EQ(response.error(), "");

  // Let's do a "reload"
  // We set to missing, because since 42 is already loaded as tank.trace
  // it should return ok and keep that one.
  request.set_trace_id(42);
  request.set_trace_path(TESTDATA_DIR + "missing.trace");
  response.Clear();
  const grpc::Status rs_reload = svc.LoadTrace(nullptr, &request, &response);
  EXPECT_TRUE(rs_reload.ok());
  EXPECT_TRUE(response.ok());
  EXPECT_EQ(response.error(), "");
}

TEST(TraceProcessorServiceImplTest, BatchQuery) {
  TraceProcessorServiceImpl svc;

  proto::LoadTraceRequest load_request;
  load_request.set_trace_id(7468186607525719778L);
  load_request.set_trace_path(TESTDATA_DIR + "tank.trace");

  proto::LoadTraceResponse load_response;
  svc.LoadTrace(nullptr, &load_request, &load_response);

  proto::QueryBatchRequest batch_request;
  auto query_params = batch_request.add_query();
  query_params->set_trace_id(7468186607525719778L);
  auto query = query_params->mutable_process_metadata_request();
  query->set_process_id(0);  // Returns all the info
  auto cpu_core_params = batch_request.add_query();
  cpu_core_params->set_trace_id(7468186607525719778L);
  cpu_core_params->mutable_cpu_core_counters_request();
  auto frame_events_params = batch_request.add_query();
  frame_events_params->set_trace_id(7468186607525719778L);
  frame_events_params->mutable_android_frame_events_request()
      ->set_layer_name_hint("foobar");
  auto frame_timeline_params = batch_request.add_query();
  frame_timeline_params->set_trace_id(7468186607525719778L);
  frame_timeline_params->mutable_android_frame_timeline_request()
      ->set_process_id(9796);

  proto::QueryBatchResponse batch_response;
  const grpc::Status rs =
      svc.QueryBatch(nullptr, &batch_request, &batch_response);
  EXPECT_TRUE(rs.ok());

  EXPECT_EQ(batch_response.result_size(), 4);

  // Result from the first query.
  auto process_metadata_result = batch_response.result(0);
  EXPECT_TRUE(process_metadata_result.ok());
  EXPECT_EQ(process_metadata_result.failure_reason(), proto::QueryResult::NONE);
  EXPECT_EQ(process_metadata_result.error(), "");
  EXPECT_TRUE(process_metadata_result.has_process_metadata_result());
  auto metadata = process_metadata_result.process_metadata_result();
  // Equialent to "SELECT COUNT(DISTINCT(upid)) FROM process"
  EXPECT_EQ(metadata.process_size(), 799);

  // Result from the second query.
  auto cpu_core_counters_result = batch_response.result(1);
  EXPECT_TRUE(cpu_core_counters_result.ok());
  EXPECT_EQ(cpu_core_counters_result.failure_reason(),
            proto::QueryResult::NONE);
  EXPECT_EQ(cpu_core_counters_result.error(), "");
  EXPECT_TRUE(cpu_core_counters_result.has_cpu_core_counters_result());
  EXPECT_EQ(cpu_core_counters_result.cpu_core_counters_result().num_cores(), 8);

  // Result from the third query.
  auto android_frame_events_result = batch_response.result(2);
  EXPECT_TRUE(android_frame_events_result.ok());
  EXPECT_EQ(android_frame_events_result.failure_reason(),
            proto::QueryResult::NONE);
  EXPECT_EQ(android_frame_events_result.error(), "");
  EXPECT_TRUE(android_frame_events_result.has_android_frame_events_result());

  // Result from the fourth query.
  auto android_frame_timeline_result = batch_response.result(3);
  EXPECT_TRUE(android_frame_timeline_result.ok());
  EXPECT_EQ(android_frame_timeline_result.failure_reason(),
            proto::QueryResult::NONE);
  EXPECT_EQ(android_frame_timeline_result.error(), "");
  EXPECT_TRUE(
      android_frame_timeline_result.has_android_frame_timeline_result());
}

TEST(TraceProcessorServiceImplTest, BatchQueryEmpty) {
  TraceProcessorServiceImpl svc;

  proto::LoadTraceRequest load_request;
  load_request.set_trace_id(42);
  load_request.set_trace_path(TESTDATA_DIR + "tank.trace");

  proto::LoadTraceResponse load_response;
  svc.LoadTrace(nullptr, &load_request, &load_response);

  proto::QueryBatchRequest batch_request;
  proto::QueryBatchResponse batch_response;
  const grpc::Status rs =
      svc.QueryBatch(nullptr, &batch_request, &batch_response);
  EXPECT_TRUE(rs.ok());

  EXPECT_EQ(batch_response.result_size(), 0);
}

TEST(TraceProcessorServiceImplTest, BatchQueryNoLoadedTrace) {
  TraceProcessorServiceImpl svc;

  proto::QueryBatchRequest batch_request;
  auto query_params = batch_request.add_query();
  query_params->set_trace_id(0);
  auto query = query_params->mutable_process_metadata_request();
  query->set_process_id(0);  // Returns all the info

  proto::QueryBatchResponse batch_response;
  const grpc::Status rs =
      svc.QueryBatch(nullptr, &batch_request, &batch_response);
  EXPECT_TRUE(rs.ok());

  EXPECT_EQ(batch_response.result_size(), 1);
  auto result = batch_response.result(0);
  EXPECT_FALSE(result.ok());
  EXPECT_EQ(result.failure_reason(), proto::QueryResult::TRACE_NOT_FOUND);
  EXPECT_EQ(result.error(), "No trace loaded.");
  EXPECT_FALSE(result.has_process_metadata_result());
}

TEST(TraceProcessorServiceImplTest, BatchQueryWrongLoadedTrace) {
  TraceProcessorServiceImpl svc;

  proto::LoadTraceRequest load_request;
  load_request.set_trace_id(42);
  load_request.set_trace_path(TESTDATA_DIR + "tank.trace");

  proto::LoadTraceResponse load_response;
  svc.LoadTrace(nullptr, &load_request, &load_response);

  proto::QueryBatchRequest batch_request;
  auto query_params = batch_request.add_query();
  query_params->set_trace_id(43);  // Different trace id.
  auto query = query_params->mutable_process_metadata_request();
  query->set_process_id(0);  // Returns all the info

  proto::QueryBatchResponse batch_response;
  const grpc::Status rs =
      svc.QueryBatch(nullptr, &batch_request, &batch_response);
  EXPECT_TRUE(rs.ok());

  EXPECT_EQ(batch_response.result_size(), 1);
  auto result = batch_response.result(0);
  EXPECT_FALSE(result.ok());
  EXPECT_EQ(result.failure_reason(), proto::QueryResult::TRACE_NOT_FOUND);
  EXPECT_EQ(result.error(), "Unknown trace 43");
  EXPECT_FALSE(result.has_process_metadata_result());
}

proto::LoadTraceResponse LoadTraceFile(TraceProcessorServiceImpl* svc,
                                       int64_t trace_id,
                                       const std::string& filename) {
  proto::LoadTraceRequest req;
  req.set_trace_id(trace_id);
  req.set_trace_path(TESTDATA_DIR + filename);
  proto::LoadTraceResponse resp;
  EXPECT_TRUE(svc->LoadTrace(nullptr, &req, &resp).ok());
  return resp;
}

proto::QueryBatchRequest MakeHeapDumpInstancesBatch(
    int64_t trace_id, const std::string& class_name, int limit = 5) {
  proto::QueryBatchRequest req;
  auto* q = req.add_query();
  q->set_trace_id(trace_id);
  auto* params = q->mutable_heap_dump_instances_request();
  params->add_class_names(class_name);
  params->set_heap_name("app");
  if (limit > 0) params->set_limit(limit);
  params->set_sort_attribute(proto::QueryParameters::SORT_RETAINED_SIZE);
  params->set_sort_descending(true);
  return req;
}

proto::QueryBatchResponse RunQueryBatch(TraceProcessorServiceImpl* svc,
                                        const proto::QueryBatchRequest& req) {
  proto::QueryBatchResponse resp;
  EXPECT_TRUE(svc->QueryBatch(nullptr, &req, &resp).ok());
  return resp;
}

bool RunHeapDumpOverview(TraceProcessorServiceImpl* svc, int64_t trace_id) {
  proto::QueryBatchRequest req;
  auto* q = req.add_query();
  q->set_trace_id(trace_id);
  q->mutable_heap_dump_request();
  auto resp = RunQueryBatch(svc, req);
  return resp.result_size() == 1 && resp.result(0).ok();
}

TEST(TraceProcessorServiceImplTest, HeapDumpInstancesAfterDaemonRestart) {
  for (const auto& [trace_file, class_name] :
       std::vector<std::pair<std::string, std::string>>{
           {"bitmap-duplicates.hprof", "android.graphics.Bitmap"},
           {"profilertester.perfetto-java-heap-dump", "java.lang.String"}}) {
    SCOPED_TRACE(trace_file);
    const auto instances_req = MakeHeapDumpInstancesBatch(1001, class_name);

    // Daemon #1: normal load flow (LoadTrace -> heap_dump_request ->
    // instances).
    TraceProcessorServiceImpl svc1;
    ASSERT_TRUE(LoadTraceFile(&svc1, 1001, trace_file).ok());
    ASSERT_TRUE(RunHeapDumpOverview(&svc1, 1001));

    const auto resp1 = RunQueryBatch(&svc1, instances_req);
    ASSERT_EQ(resp1.result_size(), 1);
    ASSERT_TRUE(resp1.result(0).ok());
    const auto& first_instances = resp1.result(0).heap_dump_instances_result();
    ASSERT_GT(first_instances.instance_size(), 0);
    EXPECT_GT(first_instances.instance(0).retained_size(), 0);

    // Daemon #2 (after idle exit / crash): QueryBatch -> TRACE_NOT_FOUND ->
    // LoadTrace only -> retry QueryBatch(heap_dump_instances_request).
    TraceProcessorServiceImpl svc2;
    const auto miss_resp = RunQueryBatch(&svc2, instances_req);
    ASSERT_EQ(miss_resp.result_size(), 1);
    EXPECT_FALSE(miss_resp.result(0).ok());
    EXPECT_EQ(miss_resp.result(0).failure_reason(),
              proto::QueryResult::TRACE_NOT_FOUND);

    ASSERT_TRUE(LoadTraceFile(&svc2, 1001, trace_file).ok());

    const auto resp2 = RunQueryBatch(&svc2, instances_req);
    ASSERT_EQ(resp2.result_size(), 1);
    EXPECT_TRUE(resp2.result(0).ok());
    EXPECT_EQ(resp2.result(0).failure_reason(), proto::QueryResult::NONE);
    const auto& recovered = resp2.result(0).heap_dump_instances_result();
    ASSERT_EQ(recovered.instance_size(), first_instances.instance_size());
    for (int i = 0; i < first_instances.instance_size(); ++i) {
      EXPECT_EQ(recovered.instance(i).id(), first_instances.instance(i).id());
      EXPECT_EQ(recovered.instance(i).type_id(),
                first_instances.instance(i).type_id());
      EXPECT_EQ(recovered.instance(i).self_size(),
                first_instances.instance(i).self_size());
      EXPECT_EQ(recovered.instance(i).retained_size(),
                first_instances.instance(i).retained_size());
      EXPECT_EQ(recovered.instance(i).depth(),
                first_instances.instance(i).depth());
    }

    // Exercise post-restart instance_ids lookup, references, and primitive
    // fields on Daemon #2 without having run heap_dump_request.
    const int64_t sample_id = first_instances.instance(0).id();
    proto::QueryBatchRequest detail_req;
    auto* by_id_q = detail_req.add_query();
    by_id_q->set_trace_id(1001);
    by_id_q->mutable_heap_dump_instances_request()->add_instance_ids(sample_id);

    auto* refs_q = detail_req.add_query();
    refs_q->set_trace_id(1001);
    auto* refs_params = refs_q->mutable_get_references_request();
    refs_params->add_instance_ids(sample_id);
    refs_params->set_fetch_forward(true);
    refs_params->set_fetch_reverse(true);

    auto* fields_q = detail_req.add_query();
    fields_q->set_trace_id(1001);
    fields_q->mutable_get_primitive_fields_request()->add_instance_ids(
        sample_id);

    const auto detail_resp = RunQueryBatch(&svc2, detail_req);
    ASSERT_EQ(detail_resp.result_size(), 3);
    EXPECT_TRUE(detail_resp.result(0).ok());
    ASSERT_EQ(
        detail_resp.result(0).heap_dump_instances_result().instance_size(), 1);
    EXPECT_EQ(
        detail_resp.result(0).heap_dump_instances_result().instance(0).id(),
        sample_id);
    EXPECT_EQ(detail_resp.result(0)
                  .heap_dump_instances_result()
                  .instance(0)
                  .retained_size(),
              first_instances.instance(0).retained_size());
    EXPECT_TRUE(detail_resp.result(1).ok());
    EXPECT_GT(detail_resp.result(1).get_references_result().reference_size(),
              0);
    EXPECT_TRUE(detail_resp.result(2).ok());
    if (trace_file == "bitmap-duplicates.hprof") {
      ASSERT_EQ(
          detail_resp.result(2).get_primitive_fields_result().instances_size(),
          1);
      EXPECT_GT(detail_resp.result(2)
                    .get_primitive_fields_result()
                    .instances(0)
                    .field_size(),
                0);
    }
  }
}

TEST(TraceProcessorServiceImplTest, HeapDumpInstancesAfterTraceReplacement) {
  TraceProcessorServiceImpl svc;

  // Load trace 1 and populate events (loads dominator tree on trace 1).
  ASSERT_TRUE(LoadTraceFile(&svc, 1, "bitmap-duplicates.hprof").ok());
  ASSERT_TRUE(RunHeapDumpOverview(&svc, 1));

  // Replacing with another trace must load the dominator tree on demand on the
  // new TraceProcessor instance.
  ASSERT_TRUE(
      LoadTraceFile(&svc, 2, "profilertester.perfetto-java-heap-dump").ok());
  const auto resp2 =
      RunQueryBatch(&svc, MakeHeapDumpInstancesBatch(2, "java.lang.String"));
  ASSERT_EQ(resp2.result_size(), 1);
  EXPECT_TRUE(resp2.result(0).ok());
  EXPECT_EQ(resp2.result(0).failure_reason(), proto::QueryResult::NONE);
  ASSERT_EQ(resp2.result(0).heap_dump_instances_result().instance_size(), 5);
  EXPECT_GT(
      resp2.result(0).heap_dump_instances_result().instance(0).retained_size(),
      0);

  // A failed LoadTrace followed by reloading trace 2 (same trace_id) must also
  // load the dominator tree on demand for the new TraceProcessor instance.
  ASSERT_FALSE(LoadTraceFile(&svc, 3, "missing.trace").ok());
  ASSERT_TRUE(
      LoadTraceFile(&svc, 2, "profilertester.perfetto-java-heap-dump").ok());
  const auto reload_resp =
      RunQueryBatch(&svc, MakeHeapDumpInstancesBatch(2, "java.lang.String"));
  ASSERT_EQ(reload_resp.result_size(), 1);
  EXPECT_TRUE(reload_resp.result(0).ok());
  EXPECT_EQ(reload_resp.result(0).failure_reason(), proto::QueryResult::NONE);
  ASSERT_EQ(reload_resp.result(0).heap_dump_instances_result().instance_size(),
            5);
  EXPECT_GT(reload_resp.result(0)
                .heap_dump_instances_result()
                .instance(0)
                .retained_size(),
            0);
}

TEST(TraceProcessorServiceImplTest, QueryBatchPropagatesHeapDumpSqlError) {
  TraceProcessorServiceImpl svc;
  ASSERT_TRUE(LoadTraceFile(&svc, 1, "bitmap-duplicates.hprof").ok());

  // Load the dominator tree module, then drop its table so Perfetto's
  // idempotent INCLUDE skips re-creating it and query 0 fails with a SQL error
  // while query 1 in the same batch still succeeds.
  ASSERT_TRUE(RunHeapDumpOverview(&svc, 1));
  ASSERT_TRUE(TraceProcessorServiceTestPeer::ExecuteSql(
      &svc, "DROP TABLE heap_graph_dominator_tree;"));

  auto batch_req = MakeHeapDumpInstancesBatch(1, "android.graphics.Bitmap");
  auto* ok_q = batch_req.add_query();
  ok_q->set_trace_id(1);
  ok_q->mutable_trace_metadata_request()->set_type("metadata");

  const auto batch_resp = RunQueryBatch(&svc, batch_req);
  ASSERT_EQ(batch_resp.result_size(), 2);

  EXPECT_FALSE(batch_resp.result(0).ok());
  EXPECT_EQ(batch_resp.result(0).failure_reason(), proto::QueryResult::OTHER);
  EXPECT_NE(batch_resp.result(0).error().find("heap_graph_dominator_tree"),
            std::string::npos);
  EXPECT_FALSE(batch_resp.result(0).has_heap_dump_instances_result());

  EXPECT_TRUE(batch_resp.result(1).ok());
  EXPECT_EQ(batch_resp.result(1).failure_reason(), proto::QueryResult::NONE);
  EXPECT_EQ(batch_resp.result(1).error(), "");
  EXPECT_TRUE(batch_resp.result(1).has_trace_metadata_result());
}

TEST(TraceProcessorServiceImplTest, ConcurrentQueryBatchAreSerialized) {
  TraceProcessorServiceImpl svc;
  ASSERT_TRUE(
      LoadTraceFile(&svc, 77, "profilertester.perfetto-java-heap-dump").ok());

  constexpr int kNumThreads = 4;
  std::vector<std::thread> threads;
  std::vector<int> counts(kNumThreads, -1);

  for (int t = 0; t < kNumThreads; ++t) {
    threads.emplace_back([&, t]() {
      const auto resp = RunQueryBatch(
          &svc, MakeHeapDumpInstancesBatch(77, "java.lang.String"));
      if (resp.result_size() == 1 && resp.result(0).ok()) {
        counts[t] = resp.result(0).heap_dump_instances_result().instance_size();
      }
    });
  }

  for (auto& th : threads) {
    th.join();
  }
  for (int t = 0; t < kNumThreads; ++t) {
    EXPECT_EQ(counts[t], 5) << "thread " << t << " failed";
  }
}

// Stands for llvm-symbolizer: LoadTrace symbolizes when it is given a file
// that isn't empty. It is never run, as the traces loaded in these tests have
// nothing to symbolize.
const std::string FAKE_LLVM_SYMBOLIZER(TESTDATA_DIR + "unity.tar");

std::string TempFilePath(const std::string& filename) {
  std::string dir = testing::TempDir();
  if (!dir.empty() && dir.back() != '/' && dir.back() != '\\') {
    dir.push_back('/');
  }
  return dir + filename;
}

// Writes the first half of the test file `filename` to a temporary file, and
// returns the path of that file.
std::string WriteTruncatedCopy(const std::string& filename) {
  std::ifstream in(TESTDATA_DIR + filename, std::ios::binary);
  const std::string content((std::istreambuf_iterator<char>(in)),
                            std::istreambuf_iterator<char>());
  EXPECT_FALSE(content.empty());
  const std::string path = TempFilePath("truncated_" + filename);
  std::ofstream out(path, std::ios::binary | std::ios::trunc);
  out.write(content.data(), static_cast<std::streamsize>(content.size() / 2));
  out.close();
  EXPECT_FALSE(out.fail());
  return path;
}

TEST(TraceProcessorServiceImplTest, LoadTraceFailsWhenNotifyEndOfFileFails) {
  // Perfetto reads the files inside a tar archive when NotifyEndOfFile is
  // called, which is when it finds out that the archive is cut short.
  const std::string trace_path = WriteTruncatedCopy("unity.tar");

  // A symbol path must not change the error: symbolization needs Flush(),
  // which would run into the failure first and hide it.
  for (const bool with_symbol_path : {false, true}) {
    SCOPED_TRACE(with_symbol_path ? "with a symbol path"
                                  : "without symbol paths");
    TraceProcessorServiceImpl svc(FAKE_LLVM_SYMBOLIZER);
    proto::LoadTraceRequest request;
    request.set_trace_id(99);
    request.set_trace_path(trace_path);
    if (with_symbol_path) {
      request.add_symbol_path(testing::TempDir());
    }

    proto::LoadTraceResponse response;
    EXPECT_TRUE(svc.LoadTrace(nullptr, &request, &response).ok());
    EXPECT_FALSE(response.ok());
    EXPECT_NE(response.error().find("Premature end of TAR file"),
              std::string::npos)
        << "Unexpected error: " << response.error();

    // No trace is left loaded, which querying the last loaded trace (id 0)
    // tells.
    const auto query_resp =
        RunQueryBatch(&svc, MakeHeapDumpInstancesBatch(0, "java.lang.String"));
    ASSERT_EQ(query_resp.result_size(), 1);
    EXPECT_FALSE(query_resp.result(0).ok());
    EXPECT_EQ(query_resp.result(0).failure_reason(),
              proto::QueryResult::TRACE_NOT_FOUND);
    EXPECT_EQ(query_resp.result(0).error(), "No trace loaded.");

    // A valid trace then loads under the same id.
    EXPECT_TRUE(
        LoadTraceFile(&svc, 99, "profilertester.perfetto-java-heap-dump").ok());
  }
  std::remove(trace_path.c_str());
}

// Writes a gzipped copy of the test file `filename` to a temporary file, and
// returns the path of that file.
std::string WriteGzippedCopy(const std::string& filename) {
  std::ifstream in(TESTDATA_DIR + filename, std::ios::binary);
  const std::string content((std::istreambuf_iterator<char>(in)),
                            std::istreambuf_iterator<char>());
  EXPECT_FALSE(content.empty());
  const std::string path = TempFilePath(filename + ".gz");
  gzFile out = gzopen(path.c_str(), "wb1");
  EXPECT_NE(out, nullptr);
  if (out != nullptr) {
    size_t offset = 0;
    while (offset < content.size()) {
      const unsigned int chunk = static_cast<unsigned int>(
          std::min<size_t>(content.size() - offset, 1u << 20));
      EXPECT_EQ(gzwrite(out, content.data() + offset, chunk),
                static_cast<int>(chunk));
      offset += chunk;
    }
    EXPECT_EQ(gzclose(out), Z_OK);
  }
  return path;
}

// Loads the trace at `trace_path` with a symbol path, and returns whether it
// was symbolized: symbolization creates the file it is asked to write the
// symbols to, even when it finds none.
bool IsSymbolized(const std::string& trace_path) {
  const std::string symbols_path = TempFilePath("symbols");
  std::remove(symbols_path.c_str());

  TraceProcessorServiceImpl svc(FAKE_LLVM_SYMBOLIZER);
  proto::LoadTraceRequest request;
  request.set_trace_id(42);
  request.set_trace_path(trace_path);
  request.add_symbol_path(testing::TempDir());
  request.set_symbolized_output_path(symbols_path);

  proto::LoadTraceResponse response;
  EXPECT_TRUE(svc.LoadTrace(nullptr, &request, &response).ok());
  EXPECT_TRUE(response.ok()) << response.error();

  const bool symbolized = std::ifstream(symbols_path).is_open();
  std::remove(symbols_path.c_str());
  return symbolized;
}

TEST(TraceProcessorServiceImplTest, LoadTraceOnlySymbolizesProtoTraceFiles) {
  EXPECT_TRUE(
      IsSymbolized(TESTDATA_DIR + "profilertester.perfetto-java-heap-dump"));
  // A gzipped proto trace: the proto is trace 1, the file itself (trace 0) is
  // gzip.
  const std::string gzipped_proto =
      WriteGzippedCopy("profilertester.perfetto-java-heap-dump");
  EXPECT_FALSE(IsSymbolized(gzipped_proto));
  std::remove(gzipped_proto.c_str());
  // A gzipped tar archive, which can't take the packets of the symbols.
  EXPECT_FALSE(
      IsSymbolized(TESTDATA_DIR + "deobfuscated.perfetto-java-heap-dump.gz"));
}

}  // namespace
}  // namespace perfetto
}  // namespace profiler
