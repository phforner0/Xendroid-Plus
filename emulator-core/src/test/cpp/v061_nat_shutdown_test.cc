// v0.6.1: a NAT probe still under way when the title ends. It searches the router
// for seconds, and must not get it back once the service has let go of it.
// nat_traversal.cc is the production one, over a router of the test's.

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <mutex>
#include <string>
#include <thread>
#include <utility>
#include <vector>

#include "xenia/kernel/net/nat_traversal.cc"

using namespace std::chrono_literals;

namespace xe {
namespace logging {
bool ShouldLog(LogLevel, uint32_t) { return false; }
namespace internal {
std::pair<char*, size_t> GetThreadBuffer() {
  static thread_local char buffer[1024];
  return {buffer, sizeof(buffer)};
}
void AppendLogLine(LogLevel, char, size_t) {}
}  // namespace internal
}  // namespace logging

namespace kernel::net {

std::atomic<int> stun_probes{0}, searches{0};
std::atomic<bool> stun_answers{true}, router_answers{true};
std::atomic<IgdStatus> router_status{IgdStatus::NotSearched};

struct UpnpManager::IgdState {};
UpnpManager::UpnpManager() = default;
UpnpManager::~UpnpManager() = default;
void UpnpManager::SetLocalIpv6(const std::string&) {}
bool UpnpManager::Discover(const std::string&, int) {
  ++searches;
  while (!router_answers) {
    std::this_thread::sleep_for(1ms);
  }
  router_status = IgdStatus::Connected;
  return true;
}
bool UpnpManager::AddPortMapping(uint16_t, uint16_t, const std::string&,
                                 const std::string&, uint16_t*) {
  return true;
}
bool UpnpManager::RemovePortMapping(uint16_t, const std::string&) {
  return true;
}
void UpnpManager::Shutdown() { router_status = IgdStatus::NotSearched; }
IgdStatus UpnpManager::status() const { return router_status; }
bool UpnpManager::is_connected() const { return false; }
bool UpnpManager::is_double_nat() const { return false; }
std::string UpnpManager::wan_address() const { return {}; }
std::string UpnpManager::last_error() const { return {}; }
std::vector<UpnpMapping> UpnpManager::mappings() const { return {}; }
const char* IgdStatusName(IgdStatus status) {
  return status == IgdStatus::Connected ? "connected" : "not_searched";
}

namespace stun {
const char* NatTypeName(NatType) { return ""; }
int NatTypeToXboxLive(NatType) { return 0; }
std::string ProbeResult::ToJson() const { return "{}"; }
ProbeResult Probe(const std::string&, const std::string&, const std::string&,
                  int) {
  ++stun_probes;
  while (!stun_answers) {
    std::this_thread::sleep_for(1ms);
  }
  return {};
}
}  // namespace stun

}  // namespace kernel::net
}  // namespace xe

using namespace xe::kernel::net;

int failures = 0;
#define CHECK(condition)                                                \
  do {                                                                  \
    if (!(condition)) {                                                 \
      std::fprintf(stderr, "FAIL line %d: %s\n", __LINE__, #condition); \
      ++failures;                                                       \
    }                                                                   \
  } while (0)

template <typename Fn>
bool Soon(Fn&& condition) {
  for (int i = 0; i < 500 && !condition(); ++i) {
    std::this_thread::sleep_for(10ms);
  }
  return condition();
}

int main() {
  auto& service = NatTraversalService::Instance();
  std::string json;
  const auto probe = [&] { json = service.ProbeNatWithUpnpJson(); };

  // The title ends while the router is being searched for.
  router_answers = false;
  std::thread searching(probe);
  CHECK(Soon([] { return searches == 1; }));
  std::thread ending([&] { service.Shutdown(); });
  std::this_thread::sleep_for(100ms);
  router_answers = true;
  searching.join();
  ending.join();
  CHECK(service.UpnpIgdStatus() == IgdStatus::NotSearched);

  // It ends before the probe gets to the router.
  service.PrepareForLaunch();
  stun_probes = 0;
  stun_answers = false;
  std::thread asking(probe);
  CHECK(Soon([] { return stun_probes == 1; }));
  service.Shutdown();
  stun_answers = true;
  asking.join();
  CHECK(searches == 1);
  CHECK(service.UpnpIgdStatus() == IgdStatus::NotSearched);
  CHECK(json.find("\"upnp_status\":\"not_searched\"") != std::string::npos);

  // The next title has its router.
  service.PrepareForLaunch();
  probe();
  CHECK(searches == 2);
  CHECK(json.find("\"upnp_status\":\"connected\"") != std::string::npos);
  service.Shutdown();

  if (failures) {
    return 1;
  }
  std::puts("v061_nat_shutdown_test: PASS");
  return 0;
}
