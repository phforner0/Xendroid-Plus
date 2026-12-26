// The waits of the GPU thread for pipelines still being created (#274, and the
// freeze of 22 to 28 s in the first scene of Gears of War 3): the end of a
// submission doesn't wait for the queue when draws of unready pipelines are
// dropped, a pipeline a draw waits for goes ahead of the preloaded ones, and the
// waits of the draws of a frame have a limit all together.
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <mutex>
#include <thread>
#include <utility>
#include <vector>

#define XENIA_GPU_PIPELINE_CREATION_PURE_LOGIC_ONLY
#include "xenia/gpu/vulkan/vulkan_pipeline_cache.h"
#define XENIA_GPU_DRAW_CUTS_PURE_LOGIC_ONLY
#include "xenia/gpu/vulkan/vulkan_command_processor.h"

namespace {

#define COLD_CHECK(cond)                                                       \
  do {                                                                         \
    if (!(cond)) {                                                             \
      std::fprintf(stderr, "v061_cold_pipeline_wait_test FAILED (%s:%d): %s\n", \
                   __FILE__, __LINE__, #cond);                                 \
      std::_Exit(1);                                                           \
    }                                                                          \
  } while (false)

using xe::gpu::draw_cuts::ColdPipelineWaitBudget;
using xe::gpu::draw_cuts::ColdPipelineWaitMs;

constexpr uint32_t kWaitMs = 16;
constexpr uint32_t kFrameLimitMs = 32;

void TestSubmissionEnd() {
  using xe::gpu::pipeline_creation::SubmissionAwaitsCreation;
  // Draws dropped until their pipelines are ready: no wait, or it would be for
  // the whole preload.
  COLD_CHECK(!SubmissionAwaitsCreation(false, true));
  COLD_CHECK(!SubmissionAwaitsCreation(true, true));
  COLD_CHECK(!SubmissionAwaitsCreation(true, false));
  // No draw may be lost: the submission waits.
  COLD_CHECK(SubmissionAwaitsCreation(false, false));
}

// A frame of draws whose pipelines never get ready in time, on a fake clock.
struct Frame {
  ColdPipelineWaitBudget& budget;
  uint64_t& now_ns;
  uint32_t frame_limit_ms;
  uint32_t waited_ms = 0;
  uint32_t calls = 0;

  uint32_t Draw(bool has_pixel_shader, bool vertex_shader_drawn) {
    uint32_t draw_ms = 0;
    const bool ready = budget.Await(
        ColdPipelineWaitMs(has_pixel_shader, has_pixel_shader ? 0xFu : 0u,
                           vertex_shader_drawn, kWaitMs),
        frame_limit_ms,
        [&](uint32_t wait_ms) {
          ++calls;
          draw_ms = wait_ms;
          now_ns += uint64_t(wait_ms) * 1000000u;
          return false;
        },
        [&]() { return now_ns; });
    COLD_CHECK(!ready);
    waited_ms += draw_ms;
    return draw_ms;
  }

  // A draw that can't be dropped, such as the first of a shadow map (#163).
  void DrawForGood(uint32_t takes_ms) {
    COLD_CHECK(budget.AwaitUnlimited(
        [&]() {
          now_ns += uint64_t(takes_ms) * 1000000u;
          return true;
        },
        [&]() { return now_ns; }));
  }
};

void TestFrameLimit() {
  ColdPipelineWaitBudget budget;
  uint64_t now_ns = 5000000000ull;

  Frame frame{budget, now_ns, kFrameLimitMs};
  for (int i = 0; i < 15; ++i) {
    // Called again for the same frame by each draw or submission.
    budget.BeginFrame(1);
    frame.Draw(true, true);
  }
  // 240 ms without the limit.
  COLD_CHECK(frame.waited_ms == kFrameLimitMs);
  // Still called with no time left, to move the pipeline ahead in the queue.
  COLD_CHECK(frame.calls == 15);

  // Draws only writing depth don't wait, but do ask for the pipeline: Gears of
  // War 3 had one missing for the 20 s of the preload.
  COLD_CHECK(frame.Draw(false, true) == 0);
  COLD_CHECK(frame.calls == 16);
  COLD_CHECK(frame.Draw(true, false) == 0);

  // The next frame has its own time. A shadow map rendered only once isn't lost
  // to the limit, but the others don't wait on top of it.
  budget.BeginFrame(2);
  Frame next{budget, now_ns, kFrameLimitMs};
  next.DrawForGood(20);
  COLD_CHECK(next.Draw(true, true) == kFrameLimitMs - 20);
  next.DrawForGood(20);
  COLD_CHECK(next.Draw(true, true) == 0);

  // A pipeline ready early leaves the rest of the time to the others.
  budget.BeginFrame(3);
  const bool ready = budget.Await(
      kWaitMs, kFrameLimitMs,
      [&](uint32_t) {
        now_ns += 1500000u;
        return true;
      },
      [&]() { return now_ns; });
  COLD_CHECK(ready);
  COLD_CHECK(budget.AllowedWaitMs(kWaitMs, kFrameLimitMs) == kWaitMs);
  COLD_CHECK(budget.AllowedWaitMs(100, kFrameLimitMs) == 30);

  // 0 is no limit.
  budget.BeginFrame(4);
  Frame unlimited{budget, now_ns, 0};
  for (int i = 0; i < 15; ++i) {
    unlimited.Draw(true, true);
  }
  COLD_CHECK(unlimited.waited_ms == 15 * kWaitMs);
}

struct Request {
  std::pair<const int, int>* pipeline;
  uint8_t priority;
  uint64_t creation_ticket;
  uint64_t promotion = 0;
};

// The order of the queue, with the draws past the limit of the frame promoting
// their pipelines without waiting.
void TestPromotionOrder() {
  constexpr int kPreloadCount = 3000;
  constexpr int kDroppedCount = 20;
  constexpr int kShadow = kPreloadCount + kDroppedCount;
  constexpr int kLater = kShadow + 1;
  std::vector<std::pair<const int, int>> pipelines;
  for (int i = 0; i <= kLater; ++i) {
    pipelines.emplace_back(i, 0);
  }
  xe::gpu::pipeline_creation::RequestHeap<Request> queue;
  for (auto& pipeline : pipelines) {
    queue.push({&pipeline, uint8_t(pipeline.first % 4), 0});
  }
  const auto promote_dropped = [&]() {
    for (int i = kPreloadCount; i < kShadow; ++i) {
      COLD_CHECK(queue.PromoteToMaxPriority(&pipelines[i].second, false));
    }
  };
  promote_dropped();
  // The first draw of a depth-only shader waits, so it goes first (#163)...
  COLD_CHECK(queue.PromoteToMaxPriority(&pipelines[kShadow].second));
  COLD_CHECK(queue.top().pipeline->first == kShadow);
  // ...and the dropped draws, repeated, don't move it back.
  promote_dropped();
  COLD_CHECK(queue.top().pipeline->first == kShadow);
  // The next one to wait passes it, and one that waits again passes both.
  COLD_CHECK(queue.PromoteToMaxPriority(&pipelines[kLater].second));
  COLD_CHECK(queue.top().pipeline->first == kLater);
  COLD_CHECK(queue.PromoteToMaxPriority(&pipelines[kPreloadCount].second));

  // The optimized link is queued with a copy of the request, at priority 0.
  Request optimized = queue.top();
  COLD_CHECK(optimized.pipeline->first == kPreloadCount);
  queue.pop();
  optimized.priority = 0;
  queue.push(optimized);
  COLD_CHECK(queue.top().pipeline->first == kLater);
  queue.pop();
  COLD_CHECK(queue.top().pipeline->first == kShadow);
  queue.pop();
  // Then the other dropped draws, also from the last one promoted, and the
  // preload by priority.
  for (int i = kShadow - 1; i > kPreloadCount; --i) {
    COLD_CHECK(queue.top().pipeline->first == i);
    queue.pop();
  }
  int last_priority = 3;
  for (int i = 0; i <= kPreloadCount; ++i) {
    COLD_CHECK(!queue.empty());
    COLD_CHECK(queue.top().priority <= last_priority);
    last_priority = queue.top().priority;
    queue.pop();
  }
  COLD_CHECK(queue.empty());
}

void TestAwaitedPipelineFirst() {
  constexpr int kCount = 500;
  constexpr int kTarget = kCount - 1;
  std::vector<std::pair<const int, int>> pipelines;
  for (int i = 0; i < kCount; ++i) {
    pipelines.emplace_back(i, 0);
  }
  std::mutex mutex;
  std::condition_variable request_cond, done_cond, idle_cond;
  xe::gpu::pipeline_creation::RequestHeap<Request> queue;
  std::vector<int> created;
  bool idle = false, stop = false;

  std::thread creation_thread([&]() {
    std::unique_lock<std::mutex> lock(mutex);
    while (true) {
      if (queue.empty()) {
        idle = true;
        idle_cond.notify_all();
      }
      request_cond.wait(lock, [&]() { return stop || !queue.empty(); });
      if (stop) {
        return;
      }
      const Request request = queue.top();
      queue.pop();
      created.push_back(request.pipeline->first);
      request.pipeline->second = 1;
      // The lock is released only to wait again for the target, or to stop.
      done_cond.notify_all();
      if (request.pipeline->first == kTarget) {
        request_cond.wait(lock, [&]() { return stop; });
        return;
      }
    }
  });

  std::unique_lock<std::mutex> lock(mutex);
  idle_cond.wait(lock, [&]() { return idle; });
  // The preload has the priorities of the draws. No notification for it: the
  // wait has to wake a creation thread.
  for (auto& pipeline : pipelines) {
    queue.push({&pipeline, 3, 0});
  }
  // Draws past the limit of the frame.
  for (int i = 0; i < 20; ++i) {
    COLD_CHECK(queue.PromoteToMaxPriority(&pipelines[i].second, false));
  }
  const bool ready = xe::gpu::pipeline_creation::PromoteAndAwait(
      queue, &pipelines[kTarget].second, lock, request_cond, done_cond,
      std::chrono::seconds(20),
      [&]() { return pipelines[kTarget].second != 0; });
  COLD_CHECK(ready);
  COLD_CHECK(created.size() == 1);
  COLD_CHECK(created[0] == kTarget);
  // The others stay queued.
  COLD_CHECK(!queue.Contains(&pipelines[kTarget].second));
  COLD_CHECK(queue.Contains(&pipelines[0].second));
  COLD_CHECK(!queue.PromoteToMaxPriority(&pipelines[kTarget].second));
  stop = true;
  lock.unlock();
  request_cond.notify_all();
  creation_thread.join();
}

}  // namespace

int main() {
  TestSubmissionEnd();
  TestFrameLimit();
  TestPromotionOrder();
  TestAwaitedPipelineFirst();
  std::printf("v061_cold_pipeline_wait_test: PASS\n");
  return 0;
}
