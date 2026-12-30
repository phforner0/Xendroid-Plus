// v0.6.1: System Link after its title ended. The thread that answers QoS probes
// and the receives still pending outlive the title for a while, and what arrives
// for them must not take this console back into the relay's room it has just
// left. The next title does go in. systemlink.cc is the production one, over real
// sockets, with a relay of the test's.

#include "v060_test_cvars.h"

#define DEFINE_transient_string(name, value, description, category) \
  TEST_CVAR(std::string, name, value)

// P2P is off here, and these bring in libjuice and the router.
#define XENIA_KERNEL_NET_NAT_TRAVERSAL_H_
#define XENIA_KERNEL_NET_P2P_MANAGER_H_

#include <atomic>
#include <chrono>
#include <cstdio>
#include <string>
#include <thread>
#include <utility>
#include <vector>

#include "xenia/base/logging.h"
#include "xenia/kernel/net/p2p_codec.h"

namespace xe {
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

namespace kernel::net {
class NatTraversalService {
 public:
  static NatTraversalService& Instance() {
    static NatTraversalService instance;
    return instance;
  }
  void SetPortOffset(int32_t) {}
  void Shutdown() {}
};
class P2pManager {
 public:
  static P2pManager& Instance() {
    static P2pManager instance;
    return instance;
  }
  bool StartHost(const std::string&, const std::string&, uint16_t) {
    return false;
  }
  std::string CreateHostOffer(const std::string&, const std::string&, uint16_t,
                              int = 0, uint32_t* = nullptr, bool = false) {
    return {};
  }
  bool ApplyPeerAnswer(const std::string&) { return false; }
  std::string AcceptHostOffer(const std::string&, const std::string&,
                              const std::string&, uint16_t, int = 0,
                              bool = false) {
    return {};
  }
  void Shutdown() {}
  bool IsActive() const { return false; }
  uint32_t LocalVirtualIp() const { return 0; }
  uint16_t InjectorPort() const { return 0; }
  void SetPortOffset(uint16_t) {}
  void RegisterSocket(uint16_t) {}
  void UnregisterSocket(uint16_t) {}
  bool SendPacket(uint32_t, uint16_t, uint16_t, const uint8_t*, size_t, bool,
                  bool = false) {
    return false;
  }
  std::string GetStatusJson() const { return "{}"; }
};
}  // namespace kernel::net
}  // namespace xe

#include "xenia/kernel/systemlink.cc"

using namespace std::chrono_literals;
using namespace xe::kernel;

int failures = 0;
#define CHECK(condition)                                                \
  do {                                                                  \
    if (!(condition)) {                                                 \
      std::fprintf(stderr, "FAIL line %d: %s\n", __LINE__, #condition); \
      ++failures;                                                       \
    }                                                                   \
  } while (0)

constexpr uint32_t kVirtualIp = systemlink::relay::kSubnetPrefix + 2;
constexpr uint8_t kSession[8] = {1, 2, 3, 4, 5, 6, 7, 8};

sockaddr_in Loopback(uint16_t port) {
  sockaddr_in address = {};
  address.sin_family = AF_INET;
  address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  address.sin_port = htons(port);
  return address;
}

// A UDP socket of the loopback network, whose receives give up after a while.
struct TestSocket {
  TestSocket() : fd(socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)) {
    const sockaddr_in any_port = Loopback(0);
    CHECK(bind(fd, reinterpret_cast<const sockaddr*>(&any_port),
               sizeof(any_port)) == 0);
  }
  uint16_t port() const {
    sockaddr_in address = {};
    socklen_t size = sizeof(address);
    getsockname(fd, reinterpret_cast<sockaddr*>(&address), &size);
    return ntohs(address.sin_port);
  }
  void Send(const std::vector<uint8_t>& data, const sockaddr_in& to) {
    sendto(fd, reinterpret_cast<const char*>(data.data()), int(data.size()), 0,
           reinterpret_cast<const sockaddr*>(&to), sizeof(to));
  }
  std::vector<uint8_t> Recv(std::chrono::milliseconds patience,
                            sockaddr_in* from = nullptr) {
    pollfd ready = {};
    ready.fd = fd;
    ready.events = POLLIN;
    if (poll(&ready, 1, int(patience.count())) <= 0) {
      return {};
    }
    std::vector<uint8_t> data(2048);
    sockaddr_in address = {};
    socklen_t size = sizeof(address);
    const auto length =
        recvfrom(fd, reinterpret_cast<char*>(data.data()), int(data.size()), 0,
                 reinterpret_cast<sockaddr*>(&address), &size);
    data.resize(length > 0 ? size_t(length) : 0);
    if (from) {
      *from = address;
    }
    return data;
  }
  socket_t fd;
};

// The relay, which lets everyone in and counts who asks.
struct Relay {
  Relay() : thread([this] { Run(); }) {}
  ~Relay() {
    stop = true;
    thread.join();
  }
  void Run() {
    while (!stop) {
      sockaddr_in from;
      const std::vector<uint8_t> in = socket.Recv(20ms, &from);
      if (!systemlink::relay::HasMagic(in.data(), in.size()) || in.size() < 13) {
        continue;
      }
      if (in[4] == systemlink::relay::kMsgLeave) {
        ++leaves;
      } else if (in[4] == systemlink::relay::kMsgJoin) {
        ++joins;
        // The magic and the room, as they came, the address and the peers.
        std::vector<uint8_t> ack(in.begin(), in.begin() + 13);
        ack[4] = systemlink::relay::kMsgJoinAck;
        for (int shift = 24; shift >= 0; shift -= 8) {
          ack.push_back(uint8_t(kVirtualIp >> shift));
        }
        ack.push_back(1);
        socket.Send(ack, from);
      }
    }
  }
  TestSocket socket;
  std::atomic<int> joins{0}, leaves{0};
  std::atomic<bool> stop{false};
  std::thread thread;
};

bool Answered(TestSocket& prober, std::chrono::milliseconds patience) {
  std::vector<uint8_t> probe = {'X', 'Q', 'O', 'S', 1, 0};
  probe.insert(probe.end(), std::begin(kSession), std::end(kSession));
  const auto deadline = std::chrono::steady_clock::now() + patience;
  do {
    prober.Send(probe, Loopback(systemlink::HostPort(systemlink::kQosPort)));
    if (!prober.Recv(100ms).empty()) {
      return true;
    }
  } while (std::chrono::steady_clock::now() < deadline);
  return false;
}

template <typename Fn>
bool Soon(Fn&& condition) {
  for (int i = 0; i < 200 && !condition(); ++i) {
    std::this_thread::sleep_for(10ms);
  }
  return condition();
}

int main() {
#if defined(_WIN32)
  WSADATA data;
  WSAStartup(MAKEWORD(2, 2), &data);
#endif
  {
    Relay relay;
    TestSocket prober;
    cvars::systemlink = true;
    cvars::systemlink_mode = "relay";
    cvars::systemlink_room = "ROOM";
    cvars::systemlink_mac = "02:22:48:00:00:01";
    cvars::systemlink_relay =
        "127.0.0.1:" + std::to_string(relay.socket.port());

    // Its title ended before the thread got to run.
    std::thread(systemlink::AnswerProbes).detach();
    std::this_thread::sleep_for(500ms);
    CHECK(relay.joins == 0);

    // A title in a room, with a session of its own.
    CHECK(systemlink::LocalAddress() == kVirtualIp);
    CHECK(systemlink::RelayActive());
    systemlink::QosSetEnabled(kSession, true);
    CHECK(Answered(prober, 5s));

    // It ends, and the others go on asking.
    systemlink::Shutdown();
    CHECK(Soon([&] { return relay.leaves == 1; }));
    const int joins = relay.joins;
    CHECK(!Answered(prober, 500ms));
    CHECK(relay.joins == joins);
    std::thread([] {
      const systemlink::WithoutStarting without_starting;
      CHECK(!systemlink::RelayActive());
      CHECK(!systemlink::IsConsole(kVirtualIp + 1));
      systemlink::Heard(kVirtualIp + 1);
    }).join();
    CHECK(relay.joins == joins);

    // The next one is in the room, and its session is answered for.
    CHECK(systemlink::LocalAddress() == kVirtualIp);
    CHECK(systemlink::RelayActive());
    CHECK(relay.joins > joins);
    systemlink::QosSetEnabled(kSession, true);
    CHECK(Answered(prober, 5s));
    systemlink::Shutdown();
    CHECK(Soon([&] { return relay.leaves == 2; }));
  }
  if (!failures) {
    std::puts("v061_systemlink_shutdown_test: PASS");
  }
  // The thread that answers the probes never ends.
  std::fflush(nullptr);
  std::_Exit(failures ? 1 : 0);
}
