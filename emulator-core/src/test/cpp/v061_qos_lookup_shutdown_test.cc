// v0.6.1: the QoS lookup of a title in System Link asks each console from a
// thread of its own, which may outlive the title by seconds. It must not take
// this console back into the room it left. xam_net.cc is the production one, over
// the same kernel as v060_xam_net_exports_test.

#include "v060_kernel_export_host.h"

// These bring in the whole kernel. What xam_net.cc uses of them is below.
#define XENIA_EMULATOR_H_
#define XENIA_KERNEL_XLIVEAPI_H_
#define XENIA_KERNEL_NET_NAT_TRAVERSAL_H_
#define XENIA_KERNEL_XAM_XAM_MODULE_H_
#define XENIA_KERNEL_XBOXKRNL_XBOXKRNL_MODULES_H_
#define XENIA_KERNEL_XBOXKRNL_XBOXKRNL_THREADING_H_
#define XENIA_KERNEL_XEVENT_H_

#include <atomic>
#include <chrono>
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <thread>
#include <vector>

#include "v060_test_guest_memory.h"
#include "v060_test_xam_exports.h"
#include "xenia/kernel/guest_scheduler.h"
#include "xenia/kernel/util/net_utils.h"
#include "xenia/kernel/xam/content_manager.h"
#include "xenia/kernel/xam/user_profile.h"
#include "xenia/kernel/xam/xnet_block_tracker.h"
#include "xenia/kernel/xam/xnet_startup_params.h"
#include "xenia/kernel/xnet.h"
#include "xenia/kernel/xsocket.h"
#include "xenia/kernel/xthread.h"

using namespace std::chrono_literals;

DEFINE_bool(log_mask_ips, true, "", "");
DEFINE_bool(upnp, false, "", "");
DEFINE_int32(network_mode, 0, "", "");

namespace xe::kernel {

// The profiles that are signed in, by the title's index.
struct TestProfile {
  xam::X_USER_SIGNIN_STATE state = xam::X_USER_SIGNIN_STATE::NotSignedIn;
  xam::X_USER_SIGNIN_STATE signin_state() const { return state; }
};
struct TestUserTracker {
  bool logged_in_to_live = false;
  bool LoggedInToLive() const { return logged_in_to_live; }
};
struct TestXamState {
  TestUserTracker tracker;
  std::map<uint32_t, TestProfile> profiles;
  TestUserTracker* user_tracker() { return &tracker; }
  TestProfile* GetUserProfile(uint32_t index) {
    const auto it = profiles.find(index);
    return it == profiles.end() ? nullptr : &it->second;
  }
};

class XEvent : public XObject {
 public:
  static const XObject::Type kObjectType = XObject::Type::Event;
  explicit XEvent(KernelState* kernel_state)
      : XObject(kernel_state, kObjectType) {}
  void Initialize(bool, bool) {}
  int32_t Set(uint32_t, bool) { return 0; }
  uint64_t native_handle() const { return 0; }
};

struct TestPlayer {
  uint64_t SessionID() const { return 0; }
  uint64_t MacAddress() const { return 0; }
};
class XLiveAPI {
 public:
  enum class InitState { Success, Failed, Pending };
  static int32_t GetCurrentNetworkMode() { return NETWORK_MODE::OFFLINE; }
  static std::string GetApiAddress() { return {}; }
  static void IpGetConsoleXnAddr(XNADDR*) {}
  static void CachePeerXnAddr(uint32_t, uint64_t, uint64_t) {}
  InitState GetInitState() const { return InitState::Success; }
  bool IsConnectedToServer() const { return false; }
  uint16_t GetPlayerPort() const { return 0; }
  std::string ResolvePublicIpString() const { return {}; }
  sockaddr_in OnlineIP() const { return {}; }
  std::unique_ptr<TestPlayer> FindPlayer(std::string) {
    return std::make_unique<TestPlayer>();
  }
  bool UpdateQoSCache(uint64_t, const std::vector<uint8_t>) { return false; }
  void QoSPost(uint64_t, uint8_t*, size_t) {}
  response_data QoSGet(uint64_t) { return {}; }
  void SetSystemlinkID(uint64_t) {}
  uint64_t GetSystemlinkID() const { return 0; }
  inline static std::map<uint32_t, uint64_t> sessionIdCache;
  inline static std::map<uint32_t, uint64_t> macAddressCache;
  inline static std::mutex xnaddrCacheMutex;
};

namespace xam {
class XamModule {
 public:
  using XNetBlockKind = xam::XNetBlockKind;
  void StartXNet(bool, std::span<const uint8_t>) {}
  void CleanupXNet(bool) {}
  StartupParams xnet_startup_params() { return {}; }
  void TrackXNetBlock(uint32_t address, XNetBlockKind kind) {
    blocks.Track(address, kind);
  }
  bool UntrackXNetBlock(uint32_t address, XNetBlockKind kind) {
    return blocks.Untrack(address, kind);
  }
  XNetBlockTracker blocks;
};
}  // namespace xam

class TestObjectTable {
 public:
  template <typename T>
  object_ref<T> LookupObject(X_HANDLE) {
    return nullptr;
  }
  template <typename T>
  std::vector<object_ref<T>> GetObjectsByType() {
    return {};
  }
};

class KernelState {
 public:
  using CompletionCallback = std::function<X_RESULT(uint32_t&, uint32_t&)>;

  Memory* memory() const { return TestMemory(); }
  uint32_t title_id() const { return 0; }
  TestObjectTable* object_table() { return &object_table_; }
  TestXamState* xam_state() { return &xam_state_; }
  XLiveAPI* GetXboxLiveAPI() { return &xbox_live_api_; }
  GuestScheduler* guest_scheduler() { return nullptr; }
  template <typename T>
  T* GetKernelModule(const std::string_view) {
    return &xam_module;
  }

  // The real one runs it on another thread, after the export returned.
  void CompleteOverlappedDeferredEx(CompletionCallback completion,
                                    uint32_t overlapped) {
    deferred.push_back({std::move(completion), overlapped});
  }
  void RunDeferred() {
    for (auto& [completion, address] : std::exchange(deferred, {})) {
      auto* const overlapped = memory()->TranslateVirtual<XAM_OVERLAPPED*>(address);
      uint32_t extended_error = 0, length = 0;
      overlapped->result = completion(extended_error, length);
      overlapped->extended_error = extended_error;
      overlapped->length = length;
    }
  }

  std::vector<std::pair<CompletionCallback, uint32_t>> deferred;
  xam::XamModule xam_module;

 private:
  TestObjectTable object_table_;
  TestXamState xam_state_;
  XLiveAPI xbox_live_api_;
};

namespace xboxkrnl {
uint32_t xeNtWaitForMultipleObjectsEx(uint32_t, xe::be<uint32_t>*, uint32_t,
                                      uint32_t, uint32_t, uint64_t*) {
  return 0;
}
uint32_t NtClose(uint32_t) { return 0; }
uint32_t xeNtSetEvent(uint32_t, xe::be<uint32_t>*) { return 0; }
uint32_t xeNtClearEvent(uint32_t) { return 0; }
uint32_t XexCheckExecutablePrivilege(uint32_t) { return 0; }
}  // namespace xboxkrnl

}  // namespace xe::kernel

#include "xenia/kernel/xam/user_data.cc"
#include "xenia/kernel/xam/user_settings.cc"
#include "xenia/kernel/xam/xam_net.cc"

// The rest of what xam_net.cc uses, which the exports under test don't reach.
namespace xe {

uint64_t Clock::QueryHostUptimeMillis() { return 0; }
void Clock::ScaleGuestDurationTimeval(int32_t*, int32_t*) {}
void Memory::Zero(uint32_t address, uint32_t size) {
  std::memset(TranslateVirtual(address), 0, size);
}
namespace threading {
void Sleep(std::chrono::microseconds) {}
}  // namespace threading

namespace kernel {

KernelState* kernel_state() {
  static KernelState state;
  return &state;
}

std::optional<in_addr> GetBoundInterfaceAddress() { return std::nullopt; }
MacAddress GetConsoleMacAddress() { return MacAddress(uint64_t(0)); }
uint64_t GetLocalMachineId(const MacAddress) { return 0; }
uint64_t GetMachineId(const uint64_t) { return 0; }
std::string ip_to_string(in_addr) { return {}; }
MacAddress::MacAddress(const uint8_t*) {}
MacAddress::MacAddress(uint64_t) {}
MacAddress::~MacAddress() = default;
const uint8_t* MacAddress::raw() const { return mac_address_; }
uint64_t MacAddress::to_uint64() const { return 0; }

void GuestScheduler::BlockCurrentThread(uint64_t, uint32_t, bool, bool) {}
bool GuestScheduler::CurrentThreadOffloadsBlockingCalls() { return false; }

XObject::XObject(KernelState* kernel_state, Type type, bool)
    : kernel_state_(kernel_state), pointer_ref_count_(1), type_(type) {}
XObject::~XObject() = default;
void XObject::Retain() {}
void XObject::Release() {}
bool XObject::ReleaseHandle() { return true; }
XSocket::XSocket(KernelState* kernel_state)
    : XObject(kernel_state, kObjectType) {}
XSocket::~XSocket() = default;
bool XSocket::Save(ByteStream*) { return false; }
bool XSocket::PostRestore() { return false; }
int XSocket::Initialize(AddressFamily, Type, Protocol) { return -1; }
uint32_t XSocket::XWSAGetLastError() { return 0; }
void XSocket::EventReset(uint32_t) {}

uint32_t test_last_error = 0;
uint32_t XThread::GetLastError() { return test_last_error; }
void XThread::SetLastError(uint32_t error_code) {
  test_last_error = error_code;
}
XThread* XThread::GetCurrentFiberThread() { return nullptr; }

namespace systemlink {
// What a lookup does with System Link: who may start it, and who only asks.
std::atomic<int> starts{0}, probes{0}, probes_that_start{0};
bool Enabled() { return true; }
uint32_t LocalAddress() {
  starts += !WithoutStarting::active();
  return 0;
}
void MacAddress(uint8_t*) {}
std::string Describe(uint32_t) { return {}; }
QosResult QosProbe(uint32_t, const uint8_t*, unsigned count) {
  probes_that_start += !WithoutStarting::active();
  ++probes;
  QosResult result;
  result.contacted = true;
  result.probes_sent = uint16_t(count);
  return result;
}
void QosRelease(const uint8_t*) {}
void QosSetData(const uint8_t*, const uint8_t*, size_t) {}
void QosSetEnabled(const uint8_t*, bool) {}
}  // namespace systemlink

namespace util {
ParsedUrl UrlCrack(std::string_view) { return {}; }
std::string UrlDecode(std::string_view) { return {}; }
bool UrlHasScheme(std::string_view) { return false; }
}  // namespace util

}  // namespace kernel
}  // namespace xe

using namespace xe;
using namespace xe::kernel;

static int failures = 0;
#define CHECK(condition)                                                \
  do {                                                                  \
    if (!(condition)) {                                                 \
      ++failures;                                                       \
      std::fprintf(stderr, "FAIL line %d: %s\n", __LINE__, #condition); \
    }                                                                   \
  } while (0)

int main() {
  ResetTestMemory(0);
  cvars::network_enabled = true;
  constexpr uint32_t kAddresses = 0x1000, kSessions = 0x1100, kQos = 0x1200;
  constexpr uint32_t kAddress = 0x2000, kSession = 0x2100;
  WriteGuest32(kAddresses, kAddress);
  WriteGuest32(kSessions, kSession);

  // From the ninth argument on they are in the title's stack, here at 0.
  constexpr uint32_t kStackArguments = 0x54;
  WriteGuest32(kStackArguments, 4);
  WriteGuest32(kStackArguments + 4 * 8, kQos);
  CHECK(CallExport("NetDll_XNetQosLookup",
                   {1, 1, kAddresses, kSessions, 0, 0, 0, 0}) == 0);
  // The title's own call is the one that starts System Link, if nothing did.
  CHECK(systemlink::starts == 1);
  const auto deadline = std::chrono::steady_clock::now() + 5s;
  const auto pending = [&] {
    return Guest<xam::XNQOS>(ReadGuest32(kQos))->count_pending;
  };
  while (pending() && std::chrono::steady_clock::now() < deadline) {
    std::this_thread::sleep_for(5ms);
  }
  CHECK(!pending());
  CHECK(systemlink::probes == 1);
  CHECK(systemlink::probes_that_start == 0);

  if (failures) {
    return 1;
  }
  std::puts("v061_qos_lookup_shutdown_test: PASS");
  return 0;
}
