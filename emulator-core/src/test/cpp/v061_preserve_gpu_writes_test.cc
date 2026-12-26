// shared_memory_preserve_gpu_writes (#284): a CPU write to a page that the GPU
// wrote only in part brings back the bytes of the GPU alone, as the rest of the
// page may be newer in guest memory (the heap of Fable II, next to its memory
// exports). shared_memory.cc and texture_cache.cc are the production files;
// Memory is faked, and the CPU writes come through the callback it registers.

#include "v060_test_cvars.h"

#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string_view>
#include <utility>
#include <vector>

#if defined(__x86_64__)
// Used only on processors with BMI1, but GCC wants it enabled for the whole file.
#include <immintrin.h>
#define _tzcnt_u64(value) uint64_t(__builtin_ctzll(value))
#endif
#include "xenia/gpu/shared_memory.cc"
#define UPDATE_from_bool(...)
#include "xenia/gpu/texture_cache.cc"
#include "xenia/memory.h"

DEFINE_bool(shm_coalesce_writewatch_pages, true, "", "GPU");
DEFINE_bool(gpu_allow_invalid_fetch_constants, false, "", "GPU");
DEFINE_uint32(vulkan_texture_cache_budget_mb, 0, "", "GPU");

#define PRESERVE_CHECK(condition)                                         \
  do {                                                                    \
    if (!(condition)) {                                                   \
      std::fprintf(stderr, "FAIL %s:%d: %s (%u KB pages, subpages %d)\n", \
                   __FILE__, __LINE__, #condition,                        \
                   uint32_t(g_page_size >> 10), int(g_subpages));         \
      std::_Exit(1);                                                      \
    }                                                                     \
  } while (0)

namespace {
size_t g_page_size = 0x1000;
bool g_subpages = false;
xe::Memory::PhysicalMemoryInvalidationCallback g_cpu_write = nullptr;
void* g_cpu_write_context = nullptr;
}  // namespace

namespace xe {

namespace memory {
size_t page_size() { return g_page_size; }
void* AllocFixed(void*, size_t length, AllocationType, PageAccess) {
  return std::calloc(1, length);
}
bool DeallocFixed(void* base, size_t, DeallocationType) {
  std::free(base);
  return true;
}
}  // namespace memory

namespace logging {
bool ShouldLog(LogLevel, uint32_t) { return false; }
namespace internal {
std::pair<char*, size_t> GetThreadBuffer() {
  static char buffer[1024];
  return {buffer, sizeof(buffer)};
}
void AppendLogLine(LogLevel, char, size_t) {}
}  // namespace internal
}  // namespace logging

void FatalError(const std::string_view) { std::abort(); }

#if XE_ARCH_AMD64
namespace amd64 {
uint64_t GetFeatureFlags() { return 0; }
}  // namespace amd64
#endif

void* Memory::RegisterPhysicalMemoryInvalidationCallback(
    PhysicalMemoryInvalidationCallback callback, void* callback_context) {
  g_cpu_write = callback;
  g_cpu_write_context = callback_context;
  return &g_cpu_write;
}
void Memory::UnregisterPhysicalMemoryInvalidationCallback(void*) {
  g_cpu_write = nullptr;
}
void Memory::EnablePhysicalMemoryAccessCallbacks(uint32_t, uint32_t, bool, bool,
                                                 PhysicalReadWatchConsumer) {}
VirtualHeap* Memory::GetPhysicalHeap() { std::abort(); }
bool BaseHeap::QueryProtectUnlocked(uint32_t, uint32_t*) const {
  std::abort();
}

// Of texture_cache.cc, for the textures, which the test has none of.
uint64_t Clock::QueryHostUptimeMillis() { return 0; }
namespace gpu {
const FormatInfo* FormatInfo::Get(uint32_t) { std::abort(); }
const char* FormatInfo::GetName(uint32_t) { std::abort(); }
void TraceWriter::WriteMemoryReadCached(uint32_t, size_t) { std::abort(); }
namespace texture_util {
TextureGuestLayout GetGuestTextureLayout(xenos::DataDimension, uint32_t,
                                         uint32_t, uint32_t, uint32_t, bool,
                                         xenos::TextureFormat, bool, bool,
                                         uint32_t) {
  std::abort();
}
void GetSubresourcesFromFetchConstant(const xenos::xe_gpu_texture_fetch_t&,
                                      uint32_t*, uint32_t*, uint32_t*,
                                      uint32_t*, uint32_t*, uint32_t*,
                                      uint32_t*) {
  std::abort();
}
int32_t GetTiledOffset2D(int32_t, int32_t, uint32_t, uint32_t) { std::abort(); }
uint8_t SwizzleSigns(const xenos::xe_gpu_texture_fetch_t&) { std::abort(); }
}  // namespace texture_util
}  // namespace gpu

}  // namespace xe

namespace {

// The tests are in this part of the physical memory.
constexpr uint32_t kBase = 0x01000000;
constexpr uint32_t kSize = 0x00040000;
constexpr uint8_t kGuestByte = 0x11;
constexpr uint8_t kHostByte = 0x22;

// Every byte differs between the two copies, so guest memory tells what came
// from the host copy.
class TestSharedMemory : public xe::gpu::SharedMemory {
 public:
  explicit TestSharedMemory(xe::Memory& memory)
      : SharedMemory(memory), guest(kSize, kGuestByte) {
    PRESERVE_CHECK(InitializeCommon());
  }
  ~TestSharedMemory() override { ShutdownCommon(); }

  // An upload of guest memory to the host copy.
  void Upload(uint32_t start, uint32_t length) {
    MakeRangeValid(start, length, false);
  }

  // A CPU write faulting in, before its bytes are stored.
  void CpuWrite(uint32_t address) {
    g_cpu_write(g_cpu_write_context, address, 4, false);
  }

  // A file read straight into physical memory, notified after its bytes are
  // there.
  void HostWrite(uint32_t start, uint32_t length) {
    g_cpu_write(g_cpu_write_context, start, length, true);
  }

  // Whether [start, start + length) alone came from the host copy, and guest
  // memory is as at the start of the test again.
  bool TakePreserved(std::vector<std::pair<uint32_t, uint32_t>> ranges) {
    std::vector<uint8_t> expected(kSize, kGuestByte);
    for (const auto& range : ranges) {
      std::fill_n(expected.begin() + (range.first - kBase), range.second,
                  kHostByte);
    }
    const bool matches = guest == expected;
    if (!matches) {
      for (uint32_t i = 0; i < kSize; ++i) {
        if (guest[i] != expected[i]) {
          std::fprintf(stderr, "first difference at %08X: %s\n", kBase + i,
                       expected[i] == kHostByte
                           ? "a GPU byte was lost"
                           : "a CPU byte was overwritten");
          break;
        }
      }
    }
    std::fill(guest.begin(), guest.end(), kGuestByte);
    return matches;
  }

  std::vector<uint8_t> guest;

 protected:
  bool CopyToGuestMemory(uint32_t start, uint32_t length) override {
    PRESERVE_CHECK(start >= kBase && start + length <= kBase + kSize);
    std::fill_n(guest.begin() + (start - kBase), length, kHostByte);
    return true;
  }
  bool SupportsSubpageUpload() const override { return true; }
  bool UploadRanges(const std::pair<uint32_t, uint32_t>*, uint32_t) override {
    return true;
  }
};

// Only the fake functions above are called on it.
alignas(xe::Memory) uint8_t g_memory_storage[sizeof(xe::Memory)];
xe::Memory& FakeMemory() {
  return *reinterpret_cast<xe::Memory*>(g_memory_storage);
}

class TestTextureCache : public xe::gpu::TextureCache {
 public:
  TestTextureCache(xe::gpu::SharedMemory& shared_memory, uint32_t scale)
      : TextureCache(
            *reinterpret_cast<const xe::gpu::RegisterFile*>(g_registers),
            shared_memory, nullptr, scale, scale) {}

 protected:
  uint32_t GetHostFormatSwizzle(TextureKey) const override { return 0; }
  uint32_t GetMaxHostTextureWidthHeight(
      xe::gpu::xenos::DataDimension) const override {
    return 0;
  }
  uint32_t GetMaxHostTextureDepthOrArraySize(
      xe::gpu::xenos::DataDimension) const override {
    return 0;
  }
  std::unique_ptr<Texture> CreateTexture(TextureKey) override {
    return nullptr;
  }
  bool LoadTextureDataFromResidentMemoryImpl(Texture&, bool, bool) override {
    return false;
  }

 private:
  // Not read.
  alignas(xe::gpu::RegisterFile) static inline uint8_t
      g_registers[sizeof(xe::gpu::RegisterFile)];
};

void TestOnlyGpuBytesPreserved() {
  cvars::shared_memory_preserve_gpu_writes = true;
  const uint32_t page = uint32_t(g_page_size);
  TestSharedMemory memory(FakeMemory());

  // An export within a page, as Fable II's 1BCF6040+240, and the CPU's data
  // after it.
  memory.RangeWrittenByGpu(kBase + 0x40, 0x240);
  memory.CpuWrite(kBase + 0x800);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + 0x40, 0x240}}));
  // It's all in guest memory now.
  memory.CpuWrite(kBase + 0x800);
  PRESERVE_CHECK(memory.TakePreserved({}));

  // The smallest unit, and neighbors on both sides of a 256-byte word of the
  // bitmap.
  memory.RangeWrittenByGpu(kBase + 0x4, 4);
  memory.RangeWrittenByGpu(kBase + 0xFC, 8);
  memory.RangeWrittenByGpu(kBase + 0x200, 0x100);
  memory.CpuWrite(kBase);
  PRESERVE_CHECK(memory.TakePreserved(
      {{kBase + 0x4, 4}, {kBase + 0xFC, 8}, {kBase + 0x200, 0x100}}));

  // Across pages, ending within the third one, as 1C933700+152D4.
  const uint32_t start = kBase + page - 0x100;
  const uint32_t length = page + 0x100 + 0x314;
  memory.RangeWrittenByGpu(start, length);
  // The first of the 64 KB invalidated together, up to the GPU's pages.
  memory.CpuWrite(kBase);
  PRESERVE_CHECK(memory.TakePreserved({{start, 0x100}}));
  memory.CpuWrite(kBase + page * 2 + 0x400);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + page * 2, 0x314}}));
  memory.CpuWrite(kBase + page);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + page, page}}));
}

void TestUploadedBytesNotPreserved() {
  cvars::shared_memory_preserve_gpu_writes = true;
  const uint32_t page = uint32_t(g_page_size);
  TestSharedMemory memory(FakeMemory());

  // The whole page is uploaded after the export, then the GPU writes another
  // part of it: the old part is the CPU's again.
  memory.RangeWrittenByGpu(kBase + 0x40, 0x40);
  memory.Upload(kBase, page);
  memory.RangeWrittenByGpu(kBase + 0x400, 0x40);
  memory.CpuWrite(kBase + 0x800);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + 0x400, 0x40}}));

  // An upload next to the GPU's page changes nothing in it.
  memory.RangeWrittenByGpu(kBase + 0x40, 0x40);
  memory.Upload(kBase + page, page);
  memory.CpuWrite(kBase);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + 0x40, 0x40}}));

  if (g_subpages) {
    // A neighbor in the same host page: a part of what the GPU wrote was
    // uploaded, the page is still written by the GPU.
    memory.RangeWrittenByGpu(kBase + 0xF00, 0x200);
    memory.Upload(kBase + 0x1000, 0x1000);
    memory.CpuWrite(kBase);
    PRESERVE_CHECK(memory.TakePreserved({{kBase + 0xF00, 0x100}}));
  }

  // An export read back into guest memory by the backend isn't copied.
  memory.RangeWrittenByGpu(kBase + 0x40, 0x40, true, true);
  memory.CpuWrite(kBase);
  PRESERVE_CHECK(memory.TakePreserved({}));

  // Its range is what it may write: the readback delivers only what it changed,
  // so what a resolve left there is still only in the GPU's copy...
  memory.RangeWrittenByGpu(kBase + 0x40, 0x40);
  memory.RangeWrittenByGpu(kBase, uint32_t(g_page_size) * 2, true, true);
  memory.CpuWrite(kBase + 0x800);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + 0x40, 0x40}}));
  // ...and nothing else of the range is.
  memory.RangeWrittenByGpu(kBase + 0x40, 0x40);
  memory.RangeWrittenByGpu(kBase + 0x60, 0x40, true, true);
  memory.CpuWrite(kBase + 0x800);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + 0x40, 0x40}}));

  // What isn't in the buffer at all replaces it.
  memory.RangeWrittenByGpu(kBase + 0x40, 0x40);
  memory.RangeWrittenByGpu(kBase + 0x60, 0x40, true, true, true);
  memory.CpuWrite(kBase + 0x800);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + 0x40, 0x20}}));
}

// What the host wrote itself is in guest memory already.
void TestHostWrite() {
  cvars::shared_memory_preserve_gpu_writes = true;
  const uint32_t page = uint32_t(g_page_size);
  TestSharedMemory memory(FakeMemory());

  // Next to the export.
  memory.RangeWrittenByGpu(kBase + 0x40, 0x40);
  memory.HostWrite(kBase + 0x800, 0x100);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + 0x40, 0x40}}));
  memory.CpuWrite(kBase);
  PRESERVE_CHECK(memory.TakePreserved({}));

  // Within the export, over its start, over its end (not in whole units), and
  // over all of it.
  memory.RangeWrittenByGpu(kBase + 0x40, 0x240);
  memory.HostWrite(kBase + 0x81, 0x102);
  PRESERVE_CHECK(
      memory.TakePreserved({{kBase + 0x40, 0x41}, {kBase + 0x183, 0xFD}}));
  memory.RangeWrittenByGpu(kBase + 0x40, 0x40);
  memory.HostWrite(kBase + 0x20, 0x30);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + 0x50, 0x30}}));
  memory.RangeWrittenByGpu(kBase + 0x40, 0x40);
  memory.HostWrite(kBase + 0x70, 0x100);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + 0x40, 0x30}}));
  memory.RangeWrittenByGpu(kBase + 0x40, 0x40);
  memory.HostWrite(kBase, page);
  PRESERVE_CHECK(memory.TakePreserved({}));

  // Across pages. The third one isn't touched, and stays the GPU's.
  memory.RangeWrittenByGpu(kBase + 0x40, page * 2);
  memory.HostWrite(kBase + page - 0x100, page);
  PRESERVE_CHECK(memory.TakePreserved(
      {{kBase + 0x40, page - 0x140}, {kBase + page * 2 - 0x100, 0x100}}));
  memory.CpuWrite(kBase + page * 2 + 0x800);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + page * 2, 0x40}}));
}

// A scaled resolve isn't in the host copy of the shared memory.
void TestScaledResolve() {
  cvars::shared_memory_preserve_gpu_writes = true;
  TestSharedMemory memory(FakeMemory());
  TestTextureCache textures(memory, 2);
  textures.MarkRangeAsResolved(kBase + 0x40, 0x100, true);
  memory.CpuWrite(kBase + 0x800);
  PRESERVE_CHECK(memory.TakePreserved({}));
  // One done at the native resolution is.
  textures.MarkRangeAsResolved(kBase + 0x40, 0x100, false);
  memory.CpuWrite(kBase + 0x800);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + 0x40, 0x100}}));
  // Over an export, or a native resolve, of the same memory.
  textures.MarkRangeAsResolved(kBase + 0x40, 0x100, false);
  textures.MarkRangeAsResolved(kBase + 0x40, 0x100, true);
  memory.CpuWrite(kBase + 0x800);
  PRESERVE_CHECK(memory.TakePreserved({}));
}

void TestSwitchedOnAfterWrites() {
  const uint32_t page = uint32_t(g_page_size);
  cvars::shared_memory_preserve_gpu_writes = false;
  TestSharedMemory memory(FakeMemory());
  memory.RangeWrittenByGpu(kBase + 0x40, 0x40);
  // Read back, so not to be copied.
  memory.RangeWrittenByGpu(kBase + page * 2 + 0x40, 0x40, true, true);
  // Switched on after the write, of which only the page (or subpage) is known.
  cvars::shared_memory_preserve_gpu_writes = true;
  memory.RangeWrittenByGpu(kBase + page + 0x40, 0x40);
  memory.CpuWrite(kBase);
  PRESERVE_CHECK(
      memory.TakePreserved({{kBase, g_subpages ? 0x1000 : page}}));
  memory.CpuWrite(kBase + page);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + page + 0x40, 0x40}}));
  // The page read back has only what is written later.
  memory.RangeWrittenByGpu(kBase + page * 2 + 0x200, 0x40);
  memory.CpuWrite(kBase + page * 2);
  PRESERVE_CHECK(memory.TakePreserved({{kBase + page * 2 + 0x200, 0x40}}));
}

void TestOff() {
  cvars::shared_memory_preserve_gpu_writes = false;
  TestSharedMemory memory(FakeMemory());
  memory.RangeWrittenByGpu(kBase + 0x40, 0x240);
  PRESERVE_CHECK(memory.IsRangeValid(kBase, 0x40));
  memory.CpuWrite(kBase + 0x800);
  PRESERVE_CHECK(memory.TakePreserved({}));
  PRESERVE_CHECK(!memory.IsRangeValid(kBase, 0x40));
}

}  // namespace

int main() {
  for (const auto& [page_size, subpages] :
       {std::pair<size_t, bool>{0x1000, false}, {0x4000, false},
        {0x4000, true}}) {
    g_page_size = page_size;
    g_subpages = subpages;
    cvars::shared_memory_subpage_tracking = subpages;
    TestOnlyGpuBytesPreserved();
    TestUploadedBytesNotPreserved();
    TestHostWrite();
    TestScaledResolve();
    TestSwitchedOnAfterWrites();
    TestOff();
  }
  std::printf("v061_preserve_gpu_writes_test: PASS\n");
  return 0;
}
