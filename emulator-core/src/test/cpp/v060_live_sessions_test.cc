// v0.6.0: Xbox Live with the netplay server: the ports it maps, the session a
// title publishes, and what its search writes in the title's memory. XLiveAPI,
// XSession, their JSON and the NAT service are the production ones; the server
// answers through HttpClient, and the router through UpnpManager.

#include "v060_kernel_export_host.h"

#define OVERRIDE_bool(name, value) (cvars::name = (value))
#define OVERRIDE_int32(name, value) (cvars::name = (value))
#define OVERRIDE_string(name, value) (cvars::name = (value))

// These bring in the whole kernel. What the sources use of them is below.
#define XENIA_EMULATOR_H_
#define XENIA_KERNEL_USER_MODULE_H_
#define XENIA_KERNEL_UTIL_GAME_INFO_DATABASE_H_
#define XENIA_UI_IMGUI_HOST_NOTIFICATION_H_

#include <algorithm>
#include <bitset>
#include <chrono>
#include <condition_variable>
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <optional>
#include <set>
#include <string>
#include <string_view>
#include <thread>
#include <tuple>
#include <vector>

#include "v060_test_guest_memory.h"
#if !defined(__ANDROID__)
#include "v061_fake_jni.h"
#endif
#include "xenia/kernel/XLiveAPI.h"
#include "xenia/kernel/util/http_client_android.h"
#include "xenia/kernel/util/jni_worker_pool.h"
#include "xenia/kernel/util/network_adapter_manager_interface.h"
#include "xenia/kernel/util/xex2_info.h"
#include "xenia/kernel/xsession.h"
#include "xenia/vfs/entry.h"
#include "xenia/vfs/file.h"

// The types around the profile, but not the profile: that one needs its files.
#define UserProfile XamUserProfile
#include "xenia/kernel/xam/user_profile.h"
#undef UserProfile
namespace xe::kernel::xam {
class UserProfile;
}
#include "xenia/kernel/xam/user_tracker.h"

DEFINE_bool(network_enabled, true, "", "");
DEFINE_int32(systemlink_port_offset, 0, "", "");
DEFINE_string(systemlink_mac, "", "", "");

using namespace std::chrono_literals;

constexpr uint32_t kTitleId = 0x4D5307E6;
constexpr uint32_t kMediaId = 0x1A2B3C4D;

namespace xe {

namespace ui {
class ImGuiDrawer;
enum class HostNotificationMessage : uint32_t {
  kInviteUnsupported = 5,
  kSessionSlotWarning = 6
};
inline void ShowHostNotification(ImGuiDrawer*, HostNotificationMessage,
                                 const std::string&, const std::string&,
                                 uint8_t = 0, uint8_t = 0) {}
}  // namespace ui

namespace kernel {

struct UserModule {
  enum ModuleFormat { kModuleFormatUndefined, kModuleFormatXex };
};

namespace xam {
// Two consoles take turns being this one.
class UserProfile {
 public:
  uint64_t offline_xuid = 0;
  uint64_t online_xuid = 0;
  bool live = true;
  uint64_t xuid() const { return offline_xuid; }
  uint64_t GetOnlineXUID() const { return online_xuid; }
  uint64_t GetLogonXUID() const { return live ? online_xuid : offline_xuid; }
  bool IsSignedInToLive() const { return live; }
  bool IsLiveEnabled() const { return live; }
  std::string name() const { return "Player"; }
  std::u16string GetPresenceString() const { return {}; }
  static bool EffectiveLiveSignin() { return true; }
  X_INVITE_INFO GetSelfInvite() const { return {}; }
  void SetSelfInvite(X_INVITE_INFO) {}
  uint32_t GetLanguage() const { return 1; }
  uint32_t GetCountry() const { return 1; }
};
}  // namespace xam

struct TestXLast {
  std::optional<std::string> SerializeMatchmakingToBase64() const {
    return "PHhsYXN0Lz4=";
  }
};
// What the title's own file says of its contexts and properties.
struct TestGameInfoDatabase {
  struct Attribute {
    bool is_matchmaking;
  };
  struct StatsView {
    struct {
      bool arbitrated;
    } view;
  };
  struct Column {
    uint16_t attribute_id;
    uint16_t aggregation_type;
  };
  std::map<uint32_t, Attribute> contexts, properties;
  TestXLast xlast;

  static std::optional<Attribute> Find(
      const std::map<uint32_t, Attribute>& attributes, uint32_t id) {
    const auto it = attributes.find(id);
    return it == attributes.end() ? std::nullopt
                                  : std::make_optional(it->second);
  }
  std::optional<Attribute> GetContext(uint32_t id) const {
    return Find(contexts, id);
  }
  std::optional<Attribute> GetProperty(uint32_t id) const {
    return Find(properties, id);
  }
  const TestXLast* GetXLast() const { return &xlast; }
  std::optional<StatsView> GetStatsView(uint32_t) const { return {}; }
  std::optional<Column> GetStatsViewColumn(uint32_t, uint32_t) const {
    return {};
  }
  std::string GetStatsViewResetType(uint32_t) const { return {}; }
};

class TestNetworkAdapter : public NetworkAdapterManagerInterface {
 public:
  void Initialize() override {}
  void SelectBestInterface() override {}
  void SetSelectedAdapterIdentifier(const std::string) override {}
  std::string GetSelectedAdapterIdentifier() const override { return {}; }
  std::string GetSelectedAdapterDescription() const override { return {}; }
  std::string GetSelectedAdapterLocalIPString() const override {
    return "192.168.0.20";
  }
  std::unordered_map<std::string, std::string> GetAdaptersIdentifiers()
      const override {
    return {};
  }
  bool IsInterfaceSelected() const override { return true; }

 protected:
  void ResetSelectedAdapter() override {}
  bool IsInterfaceWANRouting(const sockaddr_in) override { return true; }
  bool SelectSavedNetworkAdapter() override { return true; }
};

}  // namespace kernel

class Emulator {
 public:
  kernel::NetworkAdapterManagerInterface* GetNetworkAdapterManager() {
    return &adapter_;
  }
  kernel::TestGameInfoDatabase* game_info_database() { return &database_; }
  ui::ImGuiDrawer* imgui_drawer() { return nullptr; }
  std::string title_name() const { return "Halo 3"; }
  std::string title_version() const { return "1.2.3.4"; }

 private:
  kernel::TestNetworkAdapter adapter_;
  kernel::TestGameInfoDatabase database_;
};

namespace kernel {

struct TestUserTracker {
  // The contexts and properties the title set.
  std::map<uint32_t, xam::Property> attributes;

  std::vector<xam::AttributeKey> Ids(bool contexts) const {
    std::vector<xam::AttributeKey> ids;
    for (const auto& [id, attribute] : attributes) {
      if (attribute.IsContext() == contexts) {
        ids.push_back(attribute.GetPropertyId());
      }
    }
    return ids;
  }
  std::vector<xam::AttributeKey> GetUserContextIds(uint64_t) const {
    return Ids(true);
  }
  std::vector<xam::AttributeKey> GetUserPropertyIds(uint64_t) const {
    return Ids(false);
  }
  std::optional<xam::Property> GetProperty(uint64_t, uint32_t id) const {
    const auto it = attributes.find(id);
    return it == attributes.end() ? std::nullopt
                                  : std::make_optional(it->second);
  }
  std::vector<xam::UserSettingId> GetSettingIds(const xam::UserProfile*,
                                                uint32_t) const {
    return {};
  }
  std::optional<xam::UserSetting> GetSetting(const xam::UserProfile*, uint32_t,
                                             uint32_t) const {
    return {};
  }
  bool LoggedInToLive() const { return true; }
  uint32_t GetLogonState() const { return 0; }
  std::vector<xam::TitleInfo> GetPlayedTitles(uint64_t) const { return {}; }
  void RefreshGamerPuid() {}
  void AddDefaultProperties() {}
  uint32_t GetGameTypeValue(uint64_t) const {
    return X_CONTEXT_GAME_TYPE_STANDARD;
  }
  uint32_t GetGameModeValue(uint64_t) const { return 3; }
  X_RESULT CheckUserPrivilege(uint32_t, uint32_t, bool& granted) const {
    granted = true;
    return X_ERROR_SUCCESS;
  }
  void AddOwnedSession(uint64_t, X_HANDLE) {}
  void RemoveOwnedSession(uint64_t, X_HANDLE) {}
};

struct TestProfileManager {
  xam::UserProfile profile;
  std::bitset<XUserMaxUserCount> GetUsedUserSlots() const { return 1; }
  uint8_t GetUserIndexAssignedToProfile(uint64_t) const { return 0; }
  xam::UserProfile* GetProfile(uint8_t) { return &profile; }
};

struct TestXamState {
  TestProfileManager profiles;
  TestUserTracker tracker;
  TestProfileManager* profile_manager() { return &profiles; }
  TestUserTracker* user_tracker() { return &tracker; }
  xam::UserProfile* GetUserProfile(uint32_t index) {
    return index == 0 ? &profiles.profile : nullptr;
  }
  xam::UserProfile* GetUserProfile(uint64_t xuid) {
    return xuid == profiles.profile.xuid() ? &profiles.profile : nullptr;
  }
  xam::UserProfile* GetUserProfileAny(uint64_t xuid) {
    return xuid == profiles.profile.online_xuid ? &profiles.profile
                                                : GetUserProfile(xuid);
  }
  uint8_t GetUserIndexAssignedToProfileFromXUID(uint64_t xuid) {
    return GetUserProfileAny(xuid) ? 0 : XUserIndexAny;
  }
  bool IsUserSignedIn(uint32_t index) { return index == 0; }
  xam::UserProfile* GetUserProfileLive(uint64_t) { return nullptr; }
  uint32_t GetOnlineSchemaAddress() const { return 0; }
  struct TestFriendsManager* friends_manager();
};

struct TestFriendsManager {
  std::vector<X_ONLINE_FRIEND> friends;

  void AddDummyFriends(uint64_t, uint32_t) {}
  std::optional<X_ONLINE_FRIEND> GetFriendFromIndex(uint64_t,
                                                    uint32_t index) const {
    return index < friends.size() ? std::make_optional(friends[index])
                                  : std::nullopt;
  }
  bool IsFriend(uint64_t, uint64_t) const { return false; }
  std::optional<X_ONLINE_PRESENCE> GetFriendPresence(uint64_t, uint64_t) const {
    return {};
  }
  bool QueryMuteListUser(uint64_t, uint64_t) const { return false; }
  bool AddMuteListUser(uint64_t, uint64_t) const { return false; }
  bool RemoveMuteListUser(uint64_t, uint64_t) const { return false; }
};
// Everyone is subscribed to, and in the state of the last byte of their XUID.
struct TestPresenceManager {
  void Initialize(uint32_t) {}
  bool IsInitialized() const { return true; }
  bool Subscribe(uint64_t, uint64_t) const { return true; }
  bool Unsubscribe(uint64_t, uint64_t) const { return true; }
  bool IsSubscribed(uint64_t, uint64_t) const { return true; }
  std::optional<X_ONLINE_PRESENCE> GetSubscription(uint64_t,
                                                   uint64_t xuid) const {
    X_ONLINE_PRESENCE presence = {};
    presence.xuid = xuid;
    presence.state = uint32_t(xuid & 0xFF);
    std::memset(&presence.session_id, 0xAB, sizeof(presence.session_id));
    return presence;
  }
  std::unique_ptr<FriendsPresenceObjectJSON> GetFriendsPresence(
      uint64_t, const std::set<uint64_t>&) const {
    return std::make_unique<FriendsPresenceObjectJSON>();
  }
};
// No storage: the title's files are not what this is about.
struct TestFileSystem {
  vfs::Entry* ResolvePath(std::string_view) { return nullptr; }
  vfs::Entry* CreatePath(std::string_view, uint32_t) { return nullptr; }
  template <typename... Args>
  X_STATUS OpenFile(Args&&...) {
    return X_STATUS_NO_SUCH_FILE;
  }
};
struct TestXConfig {
  template <typename T>
  T ReadSetting(uint16_t, uint16_t) {
    return {};
  }
};
struct TestXexModule {
  xex2_opt_execution_info info = {};
  const xex2_opt_execution_info* opt_execution_info() const { return &info; }
};
struct TestUserModule {
  TestXexModule module;
  const TestXexModule* xex_module() const { return &module; }
  UserModule::ModuleFormat module_format() const {
    return UserModule::kModuleFormatUndefined;
  }
  template <typename T>
  X_STATUS GetOptHeader(xex2_header_keys, T**) const {
    return X_STATUS_NOT_FOUND;
  }
};

class KernelState {
 public:
  KernelState() { executable_.module.info.media_id = kMediaId; }

  static KernelState* shared();
  Memory* memory() const { return TestMemory(); }
  Emulator* emulator() { return &emulator_; }
  uint32_t title_id() const { return kTitleId; }
  bool is_title_open() const { return true; }
  XLiveAPI* GetXboxLiveAPI() const { return xbox_live_api.get(); }
  TestXamState* xam_state() { return &xam_state_; }
  TestFriendsManager* friends_manager() { return &friends_manager_; }
  TestPresenceManager* presence_manager() { return &presence_manager_; }
  TestFileSystem* file_system() { return &file_system_; }
  TestXConfig* xconfig() { return &xconfig_; }
  xex2_opt_execution_info* GetExecutionInfo() const { return nullptr; }
  TestUserModule* GetExecutableModule() { return &executable_; }
  void BroadcastNotification(uint32_t, uint32_t) {}

  // The real one runs it on another thread, once the title's call returned.
  void Dispatch(std::function<void()> function) {
    dispatched_.push_back(std::move(function));
  }
  void RunDispatched() {
    for (const auto& function : std::exchange(dispatched_, {})) {
      function();
    }
  }

  std::unique_ptr<XLiveAPI> xbox_live_api;

 private:
  Emulator emulator_;
  TestXamState xam_state_;
  TestFriendsManager friends_manager_;
  TestPresenceManager presence_manager_;
  TestFileSystem file_system_;
  TestXConfig xconfig_;
  TestUserModule executable_;
  std::vector<std::function<void()>> dispatched_;
};
TestFriendsManager* TestXamState::friends_manager() {
  return KernelState::shared()->friends_manager();
}
KernelState* KernelState::shared() {
  static KernelState state;
  return &state;
}
KernelState* kernel_state() { return KernelState::shared(); }

// The client of http_client_android.cc never answers: there is no Java here, or
// one without a network. The test's server takes its place; the rest of the file
// is what is in use.
struct HostHttpClient {
  static void InitJni(JNIEnv*);
  static HttpResponse Get(const std::string&, uint32_t);
  static HttpResponse PostJson(const std::string&, const std::string&);
  static HttpResponse PostBinary(const std::string&, const uint8_t*, size_t);
  static HttpResponse Delete(const std::string&);
  static bool Heartbeat(const std::string&);
  static void CancelAll();
  static void Shutdown();
  static std::vector<HttpResponse> GetMulti(const std::vector<std::string>&,
                                            uint32_t);
};

}  // namespace kernel
}  // namespace xe

#define HttpClient HostHttpClient
#if defined(__ANDROID__)
JavaVM* g_jvm = nullptr;
#include "xenia/kernel/util/http_client_android.cc"
#else
JavaVM fake_java_vm;
JavaVM* g_jvm = &fake_java_vm;
#define __ANDROID__ 1
#include "xenia/kernel/util/http_client_android.cc"
#undef __ANDROID__
#endif
#undef HttpClient

#include "xenia/base/byte_stream.cc"
#include "xenia/base/filesystem_wildcard.cc"
#include "xenia/kernel/XLiveAPI.cpp"
#include "xenia/kernel/json/arbitration_object_json.cc"
#include "xenia/kernel/json/base_object_json.cc"
#include "xenia/kernel/json/delete_my_profiles_json.cc"
#include "xenia/kernel/json/find_users_object_json.cc"
#include "xenia/kernel/json/friend_presence_object_json.cc"
#include "xenia/kernel/json/getusersettings_object_json.cc"
#include "xenia/kernel/json/http_response_object_json.cc"
#include "xenia/kernel/json/leaderboard_object_json.cc"
#include "xenia/kernel/json/page_gamerpics_object_json.cc"
#include "xenia/kernel/json/player_object_json.cc"
#include "xenia/kernel/json/presence_object_json.cc"
#include "xenia/kernel/json/properties_object_json.cc"
#include "xenia/kernel/json/read_user_stats_object_json.cc"
#include "xenia/kernel/json/services_json.cc"
#include "xenia/kernel/json/session_object_json.cc"
#include "xenia/kernel/json/setusersettings_object_json.cc"
#include "xenia/kernel/json/title_gamerpics_object_json.cc"
#include "xenia/kernel/json/xstorage_file_info_object_json.cc"
#include "xenia/kernel/net/nat_traversal.cc"
#include "xenia/kernel/util/friends_util.cc"
#include "xenia/kernel/util/net_utils.cc"
#include "xenia/kernel/util/url_utils.cc"
#include "xenia/kernel/xam/user_data.cc"
#include "xenia/kernel/xam/user_property.cc"
#include "xenia/kernel/xam/user_settings.cc"
#include "xenia/kernel/xam/unmarshaller/generic_unmarshaller.cc"
#include "xenia/kernel/xam/unmarshaller/schema_in_memory.cc"
#include "xenia/kernel/xam/unmarshaller/unmarshaller.cc"
#include "xenia/kernel/xam/unmarshaller/xaccount_getuserinfo_unmarshaller.cc"
#include "xenia/kernel/xam/unmarshaller/xinvite_send_unmarshaller.cc"
#include "xenia/kernel/xam/unmarshaller/xlivebase_task.cc"
#include "xenia/kernel/xam/unmarshaller/xonline_query_search_unmarshaller.cc"
#include "xenia/kernel/xam/unmarshaller/xstorage_delete_unmarshaller.cc"
#include "xenia/kernel/xam/unmarshaller/xstorage_download_unmarshaller.cc"
#include "xenia/kernel/xam/unmarshaller/xstorage_enumerate_unmarshaller.cc"
#include "xenia/kernel/xam/unmarshaller/xstorage_upload_unmarshaller.cc"
#include "xenia/kernel/xam/unmarshaller/xstring_verify_unmarshaller.cc"
#include "xenia/kernel/xam/unmarshaller/xuser_estimate_rank_for_ratings_unmarshaller.cc"
#include "xenia/kernel/xam/unmarshaller/xuser_findusers_unmarshaller.cc"
#include "xenia/kernel/xenumerator.cc"
#include "xenia/kernel/xsession.cc"

// Last: it has names of its own outside any function.
#include "xenia/kernel/xam/apps/xlivebase_app.cc"

namespace xe {

namespace vfs {
Entry* Entry::CreateEntry(const std::string_view, uint32_t) { return nullptr; }
bool Entry::Delete() { return false; }
Entry* Entry::IterateChildren(const filesystem::WildcardEngine&, size_t*) {
  return nullptr;
}
}  // namespace vfs

namespace kernel {

XObject::XObject(KernelState* kernel_state, Type type, bool)
    : kernel_state_(kernel_state), pointer_ref_count_(1), type_(type) {
  handles_.push_back(0xF8000010);
}
XObject::~XObject() = default;
// The last one given to the title, which the object table would keep.
XObject* last_object = nullptr;
void XObject::Retain() { ++pointer_ref_count_; }
void XObject::Release() { last_object = this; }
// No save states here, nor files.
XObject::XObject(Type type) : XObject(nullptr, type) {}
bool XObject::SaveObject(ByteStream*) { return false; }
bool XObject::RestoreObject(ByteStream*) { return false; }
KernelState* XObject::kernel_state() const { return kernel_state_; }
Emulator* XObject::emulator() const { return kernel_state_->emulator(); }
Memory* XObject::memory() const { return kernel_state_->memory(); }
uint8_t* XObject::CreateNative(uint32_t size) {
  return memory()->TranslateVirtual(memory()->SystemHeapAlloc(size));
}

namespace xam {
bool IsXNetInitialized() { return true; }
// As in app_manager.cc, which brings in every other app.
App::App(KernelState* kernel_state, uint32_t app_id)
    : kernel_state_(kernel_state),
      memory_(kernel_state->memory()),
      app_id_(app_id) {}
}  // namespace xam

namespace xboxkrnl {
bool XexCheckExecutablePrivilege(uint32_t) { return false; }
}  // namespace xboxkrnl

// Only what is read of it here, off but where a test turns it on.
namespace systemlink {
bool enabled = false;
// The questions that start the real one and join its room.
uint32_t starts = 0;
bool Enabled() { return enabled; }
bool P2pActive() { return false; }
uint32_t LocalAddress() {
  ++starts;
  return enabled ? 0x0A000002u : 0;
}
void MacAddress(uint8_t mac[6]) { std::memset(mac, 0, 6); }
}  // namespace systemlink

namespace net {

// The router: every port it was asked to open, as {inside, outside}.
struct TestRouter {
  std::mutex mutex;
  std::condition_variable changed;
  std::vector<std::pair<uint16_t, uint16_t>> opened;

  std::vector<std::pair<uint16_t, uint16_t>> WaitFor(size_t count) {
    std::unique_lock<std::mutex> lock(mutex);
    changed.wait_for(lock, 10s, [&] { return opened.size() >= count; });
    return opened;
  }
} router;

struct UpnpManager::IgdState {};
UpnpManager::UpnpManager() = default;
UpnpManager::~UpnpManager() = default;
void UpnpManager::SetLocalIpv6(const std::string&) {}
bool UpnpManager::Discover(const std::string&, int) { return true; }
bool UpnpManager::AddPortMapping(uint16_t internal_port, uint16_t external_port,
                                 const std::string&, const std::string&,
                                 uint16_t* mapped_external_port) {
  std::lock_guard<std::mutex> lock(router.mutex);
  router.opened.emplace_back(internal_port, external_port);
  router.changed.notify_all();
  if (mapped_external_port) {
    *mapped_external_port = external_port;
  }
  return true;
}
bool UpnpManager::RemovePortMapping(uint16_t, const std::string&) {
  return true;
}
void UpnpManager::Shutdown() {}
IgdStatus UpnpManager::status() const { return IgdStatus::Connected; }
bool UpnpManager::is_connected() const { return true; }
bool UpnpManager::is_double_nat() const { return false; }
std::string UpnpManager::wan_address() const { return {}; }
std::string UpnpManager::last_error() const { return {}; }
std::vector<UpnpMapping> UpnpManager::mappings() const { return {}; }
const char* IgdStatusName(IgdStatus) { return ""; }

namespace stun {
const char* NatTypeName(NatType) { return ""; }
int NatTypeToXboxLive(NatType) { return 1; }
std::string ProbeResult::ToJson() const { return "{}"; }
ProbeResult Probe(const std::string&, const std::string&, const std::string&,
                  int) {
  ProbeResult result;
  result.primary_v4.valid = true;
  result.primary_v4.ip = "203.0.113.99";
  return result;
}
}  // namespace stun

}  // namespace net

// A session, as the server keeps it.
struct ServerSession {
  std::string id, xuid, host_address, mac_address;
  uint32_t flags = 0, port = 0;
  uint32_t public_slots = 0, private_slots = 0;
  uint32_t open_public = 0, open_private = 0;
  uint32_t filled_public = 0, filled_private = 0;
  std::vector<std::string> properties;

  // SessionPresentationMapper.ts of Xenia-WebServices.
  std::string Json() const {
    return fmt::format(
        R"({{"id":"{}","flags":{},"hostAddress":"{}","macAddress":"{}",)"
        R"("publicSlotsCount":{},"privateSlotsCount":{},)"
        R"("openPublicSlotsCount":{},"openPrivateSlotsCount":{},)"
        R"("filledPublicSlotsCount":{},"filledPrivateSlotsCount":{},)"
        R"("port":{}}})",
        id, flags, host_address, mac_address, public_slots, private_slots,
        open_public, open_private, filled_public, filled_private, port);
  }
};

HttpResponse Json(int32_t status, std::string_view body) {
  return {status, {body.begin(), body.end()}, {}};
}

// What Xenia-WebServices does with the requests about sessions.
struct TestServer {
  struct Request {
    std::string line, body;
  };

  std::mutex mutex;
  std::condition_variable asked;
  std::string client_address;
  std::vector<ServerSession> sessions;
  std::vector<Request> requests;
  // Answers a case wants instead, by request line.
  std::map<std::string, HttpResponse> answers;

  HttpResponse Answer(std::string_view method, const std::string& url,
                      const std::string& body) {
    std::lock_guard<std::mutex> lock(mutex);
    const std::string path = url.substr(url.find("/v1/") + 4);
    const std::string line = fmt::format("{} {}", method, path);
    requests.push_back({line, body});
    asked.notify_all();
    const auto answer = answers.find(line);
    return answer == answers.end() ? Answer(line, body) : answer->second;
  }

  // Whether |line| was asked, waiting for it if it comes from another thread.
  bool WaitFor(const std::string& line) {
    std::unique_lock<std::mutex> lock(mutex);
    return asked.wait_for(lock, 10s, [&] { return Find(line) != nullptr; });
  }
  size_t Count(std::string_view prefix) {
    std::lock_guard<std::mutex> lock(mutex);
    return std::ranges::count_if(requests, [&](const Request& request) {
      return request.line.starts_with(prefix);
    });
  }
  // The body of the last |line|.
  std::string Body(const std::string& line) {
    std::lock_guard<std::mutex> lock(mutex);
    const Request* const request = Find(line);
    return request ? request->body : std::string();
  }

 private:
  const Request* Find(const std::string& line) const {
    const auto last = std::ranges::find(
        requests.rbegin(), requests.rend(), line, &Request::line);
    return last == requests.rend() ? nullptr : &*last;
  }

  HttpResponse Answer(const std::string& line, const std::string& body) {
    static const std::string kSessions =
        fmt::format("title/{:08X}/sessions", kTitleId);
    if (line == "GET whoami") {
      return Json(200, fmt::format(R"({{"address":"{}"}})", client_address));
    }
    if (line.starts_with("DELETE DeleteSessions/")) {
      const std::string mac = line.substr(std::strlen("DELETE DeleteSessions/"));
      std::erase_if(sessions, [&](const ServerSession& session) {
        return session.mac_address == mac;
      });
      return Json(200, "{}");
    }
    if (line == "DELETE DeleteSessions") {
      std::erase_if(sessions, [&](const ServerSession& session) {
        return session.host_address == client_address;
      });
      return Json(200, "{}");
    }
    if (line == "POST " + kSessions) {
      return Create(body);
    }
    if (line == "POST " + kSessions + "/search") {
      return Search(body);
    }
    const size_t id_at = line.find(kSessions + "/");
    if (id_at != std::string::npos) {
      const std::string id = line.substr(id_at + kSessions.size() + 1, 16);
      const auto session = std::ranges::find(sessions, id, &ServerSession::id);
      if (session != sessions.end()) {
        const std::string of = line.substr(0, id_at) + kSessions + "/" + id;
        if (line == of) {
          return Json(200, session->Json());
        }
        if (line == of + "/properties") {
          session->properties = Strings(body);
          return Json(201, "{}");
        }
        if (line.starts_with(of + "/properties/")) {
          return Json(200, Properties(session->properties));
        }
      }
    }
    return Json(404, R"({"statusCode":404,"message":"Not Found"})");
  }

  HttpResponse Create(const std::string& body) {
    rapidjson::Document json;
    json.Parse(body.c_str());
    ServerSession session;
    session.id = json["sessionId"].GetString();
    session.xuid = json["xuid"].GetString();
    session.host_address = json["hostAddress"].GetString();
    session.mac_address = json["macAddress"].GetString();
    session.flags = json["flags"].GetUint();
    session.port = json["port"].GetUint();
    session.public_slots = json["publicSlotsCount"].GetUint();
    session.private_slots = json["privateSlotsCount"].GetUint();
    // The host is in.
    session.filled_public = 1;
    session.open_public = session.public_slots - 1;
    session.open_private = session.private_slots;
    sessions.push_back(std::move(session));
    return Json(201, "{}");
  }

  // findAdvertisedSessions of SessionRepository.ts, but the title's filters.
  HttpResponse Search(const std::string& body) {
    rapidjson::Document json;
    json.Parse(body.c_str());
    std::string found;
    for (const ServerSession& session : sessions) {
      if (session.xuid == json["searcher_xuid"].GetString() ||
          session.properties.empty()) {
        continue;
      }
      found += (found.empty() ? "" : ",") + session.Json();
    }
    return Json(201, "[" + found + "]");
  }

  static std::vector<std::string> Strings(const std::string& body) {
    rapidjson::Document json;
    json.Parse(body.c_str());
    std::vector<std::string> strings;
    for (const auto& property : json["properties"].GetArray()) {
      strings.push_back(property.GetString());
    }
    return strings;
  }

 public:
  static std::string Properties(const std::vector<std::string>& properties) {
    std::string list;
    for (const std::string& property : properties) {
      list += fmt::format(R"({}"{}")", list.empty() ? "" : ",", property);
    }
    return fmt::format(R"({{"properties":[{}]}})", list);
  }
} server;

HttpResponse HttpClient::Get(const std::string& url, uint32_t) {
  return server.Answer("GET", url, {});
}
HttpResponse HttpClient::PostJson(const std::string& url,
                                  const std::string& body) {
  return server.Answer("POST", url, body);
}
HttpResponse HttpClient::PostBinary(const std::string& url, const uint8_t* data,
                                    size_t size) {
  return server.Answer("POST", url, {data, data + size});
}
HttpResponse HttpClient::Delete(const std::string& url) {
  return server.Answer("DELETE", url, {});
}
bool HttpClient::Heartbeat(const std::string&) { return true; }
void HttpClient::CancelAll() {}
void HttpClient::Shutdown() {}
std::vector<HttpResponse> HttpClient::GetMulti(
    const std::vector<std::string>& urls, uint32_t) {
  std::vector<HttpResponse> responses;
  for (const std::string& url : urls) {
    responses.push_back(Get(url));
  }
  return responses;
}

}  // namespace kernel
}  // namespace xe

namespace {

using namespace xe;
using namespace xe::kernel;

int failures = 0;
#define CHECK(condition)                                                   \
  do {                                                                     \
    if (!(condition)) {                                                    \
      std::fprintf(stderr, "FAIL line %d: %s\n", __LINE__, #condition);    \
      ++failures;                                                          \
    }                                                                      \
  } while (0)

const std::string kSessionsPath =
    fmt::format("title/{:08X}/sessions", kTitleId);
const std::string kPortsRequest = fmt::format("GET title/{:08X}/ports", kTitleId);

struct Console {
  uint64_t offline_xuid, online_xuid;
  const char* mac;
  const char* address;
};
constexpr Console kHost = {0xE000000000000A01, 0x0009000000000A01,
                           "02:22:48:0A:0B:01", "203.0.113.10"};
constexpr Console kGuest = {0xE000000000000A02, 0x0009000000000A02,
                            "02:22:48:0A:0B:02", "203.0.113.20"};

// Starts |console| up as the app does, up to its last request.
void PowerOn(const Console& console) {
  KernelState* const state = kernel_state();
  state->xbox_live_api.reset();
  xam::UserProfile& profile = state->xam_state()->profiles.profile;
  profile.offline_xuid = console.offline_xuid;
  profile.online_xuid = console.online_xuid;
  cvars::systemlink_mac = console.mac;
  cvars::network_mode = NETWORK_MODE::XBOXLIVE;
  {
    std::lock_guard<std::mutex> lock(server.mutex);
    server.client_address = console.address;
    server.requests.clear();
  }
  state->xbox_live_api = std::make_unique<XLiveAPI>();
  state->xbox_live_api->InitAsync();
  std::string expected_mac;
  for (const char* p = console.mac; *p; ++p) {
    if (*p != ':') expected_mac.push_back(*p);
  }
  CHECK(server.WaitFor("DELETE DeleteSessions/" + expected_mac));
  CHECK(state->xbox_live_api->IsConnectedToServer());
}

XLiveAPI& Live() { return *kernel_state()->xbox_live_api; }

// ---- The ports ----

using Ports = std::vector<std::pair<uint16_t, uint16_t>>;

void AnswerPorts(std::string_view json) {
  std::lock_guard<std::mutex> lock(server.mutex);
  server.answers[kPortsRequest] = Json(200, json);
}

// The ports the router opened by the time |console| was on.
Ports OpenedAtPowerOn(const Console& console, size_t count) {
  {
    std::lock_guard<std::mutex> lock(net::router.mutex);
    net::router.opened.clear();
  }
  PowerOn(console);
  net::router.WaitFor(count);
  // Waits for the requests still on their threads.
  net::NatTraversalService::Instance().Shutdown();
  net::NatTraversalService::Instance().PrepareForLaunch();
  std::lock_guard<std::mutex> lock(net::router.mutex);
  return net::router.opened;
}

// XSocket::Bind asks for the port of the server's list, moved by the offset.
uint16_t PortOfSocket(uint16_t guest_port) {
  const uint16_t mapped = Live().GetMappedBindPort(guest_port);
  return net::NatTraversalService::Instance().TranslateGuestPort(
      mapped ? mapped : guest_port);
}

void TestRouterOpensThePortsOfTheSockets() {
  cvars::upnp = true;
  AnswerPorts(R"({"connect":[{"port":1000,"mappedTo":36000}],)"
              R"("bind":[{"port":1000,"mappedTo":36000}]})");
  cvars::systemlink_port_offset = 0;
  CHECK((OpenedAtPowerOn(kHost, 1) == Ports{{36000, 36000}}));
  CHECK(PortOfSocket(1000) == 36000);
  CHECK(Live().GetMappedConnectPort(1000) == 36000);

  // A second device behind the same router: the first has 36000.
  cvars::systemlink_port_offset = 50;
  CHECK((OpenedAtPowerOn(kGuest, 1) == Ports{{36050, 36050}}));
  CHECK(PortOfSocket(1000) == 36050);
  // The other side's offset is its own.
  CHECK(Live().GetMappedConnectPort(1000) == 36000);
  CHECK(Live().GetReverseMappedBindPort(36000) == 1000);

  // Android gives no app a port below 1024.
  AnswerPorts(R"({"bind":[{"port":3074,"mappedTo":1000}]})");
  cvars::systemlink_port_offset = 0;
  CHECK((OpenedAtPowerOn(kHost, 1) == Ports{{11000, 11000}}));
  CHECK(PortOfSocket(3074) == 11000);
  cvars::upnp = false;
}

void TestPortsThatAreNotPorts() {
  cvars::upnp = true;
  const std::string entries =
      R"([{"port":"1000","mappedTo":36000},{"port":1001,"mappedTo":101536},)"
      R"({"port":-1,"mappedTo":36002},{"port":1003,"mappedTo":null},)"
      R"({"port":1004},7,null,{"port":66541,"mappedTo":36005},)"
      R"({"port":1006,"mappedTo":36006}])";
  AnswerPorts(fmt::format(R"({{"connect":{0},"bind":{0}}})", entries));
  CHECK((OpenedAtPowerOn(kHost, 1) == Ports{{36006, 36006}}));
  CHECK(Live().GetMappedBindPort(1006) == 36006);
  CHECK(Live().GetMappedConnectPort(1006) == 36006);
  // 101536 and 66541 are 36000 and 1005 in 16 bits.
  for (const uint16_t port : {1000, 1001, 1003, 1004, 1005, 0xFFFF}) {
    CHECK(Live().GetMappedBindPort(port) == 0);
    CHECK(Live().GetMappedConnectPort(port) == 0);
  }
  cvars::upnp = false;
}

// Only System Link used to set it, and the Live tab offers it with that off.
void TestNumbersOutOfRange() {
  for (const char* number : {"0", "0x1F", "00000000DEADbeef"}) {
    CHECK(xe::kernel::IsHexNumber(number));
  }
  for (const char* text : {"", "0x", "0xZ", "1234GARBAGE", "00:11:22:33:44:55",
                           "10000000000000000"}) {
    CHECK(!xe::kernel::IsHexNumber(text));
  }
  CHECK(xe::kernel::IsHexNumber("FFFFFFFF", UINT32_MAX));
  CHECK(!xe::kernel::IsHexNumber("100000000", UINT32_MAX));

  xe::kernel::SessionObjectJSON session;
  session.xe::kernel::BaseObjectJSON::Deserialize(R"({"port":36000})");
  CHECK(session.Port() == 36000);
  session.xe::kernel::BaseObjectJSON::Deserialize(R"({"port":65537})");
  CHECK(session.Port() == 36000);
}

void TestPortOffsetWithoutSystemLink() {
  AnswerPorts("{}");
  net::NatTraversalService::Instance().SetPortOffset(0);
  cvars::systemlink_port_offset = 50;
  PowerOn(kHost);
  CHECK(net::NatTraversalService::Instance().PortOffset() == 50);
  CHECK(Live().GetPlayerPort() == 36050);
  CHECK(PortOfSocket(1000) == 11050);

  cvars::systemlink_port_offset = 0;
  PowerOn(kHost);
  CHECK(Live().GetPlayerPort() == 36000);
}

// ---- Publishing and reading sessions ----

constexpr uint32_t kContext = 0x00000001;
constexpr uint32_t kSkill = 0x10000002;
constexpr uint32_t kRoomName = 0x40000003;
constexpr uint32_t kBuffer = 0x10000;
constexpr uint32_t kBufferSize = 0x4000;
constexpr uint32_t kRoomFlags = HOST | PRESENCE | MATCHMAKING | PEER_NETWORK;

// What the title sets before it opens a room.
void SetAttributes() {
  auto& attributes = kernel_state()->xam_state()->tracker.attributes;
  attributes.clear();
  attributes.emplace(kContext, xam::Property(kContext, uint32_t{7}));
  attributes.emplace(kSkill, xam::Property(kSkill, int32_t{1234}));
  // As a title gives it: its own big-endian bytes.
  uint8_t name[] = {0, 'S', 0, 'a', 0, 'l', 0, 'a', 0, 0};
  attributes.emplace(kRoomName,
                     xam::Property(kRoomName, sizeof(name), name));
  auto* const database = kernel_state()->emulator()->game_info_database();
  database->contexts[kContext] = {true};
  database->properties[kSkill] = {true};
  database->properties[kRoomName] = {true};
}

XSESSION_INFO Publish(XSession& session) {
  SetAttributes();
  CHECK(session.CreateSession(0, 4, 2, kRoomFlags, 0x100, 0x200) ==
        X_ERROR_SUCCESS);
  kernel_state()->RunDispatched();
  return *TestMemory()->TranslateVirtual<XSESSION_INFO*>(0x100);
}

X_RESULT Search(uint32_t buffer_size = kBufferSize) {
  XGI_SESSION_SEARCH search = {};
  search.num_results = 10;
  search.results_buffer_size = buffer_size;
  search.search_results_ptr = kBuffer;
  return XSession::GetSessions(kernel_state(), &search, 1);
}

X_RESULT SearchById(XNKID id) {
  XGI_SESSION_SEARCH_BYID search = {};
  search.session_id = id;
  search.results_buffer_size = kBufferSize;
  search.search_results_ptr = kBuffer;
  return XSession::GetSessionByID(kernel_state(), &search);
}

const XSESSION_SEARCHRESULT_HEADER& Header() {
  return *TestMemory()->TranslateVirtual<XSESSION_SEARCHRESULT_HEADER*>(
      kBuffer);
}

const XSESSION_SEARCHRESULT& Result(uint32_t index) {
  return TestMemory()->TranslateVirtual<XSESSION_SEARCHRESULT*>(
      Header().search_results_ptr)[index];
}

bool InBuffer(uint32_t address, size_t size, uint32_t buffer_size) {
  return address >= kBuffer && address + size <= kBuffer + buffer_size;
}

bool UntouchedFrom(uint32_t address) {
  for (uint32_t i = address; i < kBuffer + kBufferSize + 0x100; ++i) {
    if (test_guest_memory[i] != 0xCD) {
      return false;
    }
  }
  return true;
}

// The room |console| hosted, as the other console reads it.
void CheckRoom(const XSESSION_SEARCHRESULT& room, const XSESSION_INFO& info,
               uint32_t buffer_size) {
  CHECK(XNKIDtoUint64(const_cast<XNKID*>(&room.info.sessionID)) ==
        XNKIDtoUint64(const_cast<XNKID*>(&info.sessionID)));
  CHECK(room.info.hostAddress.ina.s_addr == ip_to_in_addr(kHost.address).s_addr);
  CHECK(room.info.hostAddress.wPortOnline == 36000);
  CHECK(room.info.hostAddress.abEnet[0] == 0x02);
  CHECK(room.info.hostAddress.abEnet[5] == 0x01);
  CHECK(room.open_public_slots == 3);
  CHECK(room.open_private_slots == 2);
  CHECK(room.filled_public_slots == 1);
  CHECK(room.filled_private_slots == 0);

  CHECK(room.contexts_count == 1);
  CHECK(InBuffer(room.contexts_ptr, sizeof(xam::XUSER_CONTEXT), buffer_size));
  const auto* context =
      TestMemory()->TranslateVirtual<xam::XUSER_CONTEXT*>(room.contexts_ptr);
  CHECK(context->context_id == kContext);
  CHECK(context->value == 7);

  CHECK(room.properties_count == 2);
  CHECK(InBuffer(room.properties_ptr, 2 * sizeof(xam::XUSER_PROPERTY),
                 buffer_size));
  for (uint32_t i = 0; i < 2; ++i) {
    // A title reads it where it is; here it is copied out to be aligned.
    xam::XUSER_PROPERTY property;
    std::memcpy(&property,
                TestMemory()->TranslateVirtual(room.properties_ptr +
                                               i * sizeof(property)),
                sizeof(property));
    if (property.property_id == kSkill) {
      CHECK(property.data.data.s32 == 1234);
    } else {
      CHECK(property.property_id == kRoomName);
      const uint32_t size = property.data.data.binary.size;
      const uint32_t ptr = property.data.data.binary.ptr;
      CHECK(size == 10);
      CHECK(InBuffer(ptr, size, buffer_size));
      const uint8_t kName[] = {0, 'S', 0, 'a', 0, 'l', 0, 'a', 0, 0};
      CHECK(std::memcmp(TestMemory()->TranslateVirtual(ptr), kName, 10) == 0);
    }
  }
}

// Turns the other console on without the server forgetting the rooms.
void PowerOnAfter(const Console& console) {
  kernel_state()->xbox_live_api.reset();
  std::vector<ServerSession> rooms;
  {
    std::lock_guard<std::mutex> lock(server.mutex);
    rooms = server.sessions;
    server.answers.clear();
  }
  PowerOn(console);
  std::lock_guard<std::mutex> lock(server.mutex);
  server.sessions = rooms;
}

struct Room {
  XSession session{kernel_state()};
  XSESSION_INFO info;
};

std::unique_ptr<Room> HostRoom() {
  {
    std::lock_guard<std::mutex> lock(server.mutex);
    server.answers.clear();
    server.sessions.clear();
  }
  ResetTestMemory();
  PowerOn(kHost);
  auto room = std::make_unique<Room>();
  room->info = Publish(room->session);
  return room;
}

void TestNoRoom() {
  ResetTestMemory();
  {
    std::lock_guard<std::mutex> lock(server.mutex);
    server.sessions.clear();
    server.answers.clear();
  }
  PowerOn(kGuest);
  CHECK(Search() == X_ERROR_SUCCESS);
  CHECK(Header().search_results_count == 0);
  CHECK(Header().search_results_ptr == 0);
  CHECK(UntouchedFrom(kBuffer + kBufferSize));
}

void TestOtherConsoleFindsTheRoom() {
  const auto room = HostRoom();
  CHECK(server.Count("POST " + kSessionsPath) == 2);  // Room and properties.

  // The host's own search does not list it.
  CHECK(Search() == X_ERROR_SUCCESS);
  CHECK(Header().search_results_count == 0);
  CHECK(server.Body("POST " + kSessionsPath + "/search")
            .find("0009000000000A01") != std::string::npos);

  PowerOnAfter(kGuest);
  ResetTestMemory();
  const uint32_t heap = test_system_heap_next;
  CHECK(Search() == X_ERROR_SUCCESS);
  CHECK(Header().search_results_count == 1);
  CHECK(Header().search_results_ptr ==
        kBuffer + sizeof(XSESSION_SEARCHRESULT_HEADER));
  if (Header().search_results_count == 1) {
    CheckRoom(Result(0), room->info, kBufferSize);
  }
  // Nothing of a search outlives the title's buffer.
  CHECK(test_system_heap_next == heap);
  CHECK(UntouchedFrom(kBuffer + kBufferSize));
}

void TestSeveralRooms() {
  const auto room = HostRoom();
  {
    std::lock_guard<std::mutex> lock(server.mutex);
    for (const char* id : {"8000000000000002", "8000000000000003"}) {
      ServerSession copy = server.sessions.front();
      copy.id = id;
      server.sessions.push_back(copy);
    }
  }
  PowerOnAfter(kGuest);
  ResetTestMemory();
  CHECK(Search() == X_ERROR_SUCCESS);
  CHECK(Header().search_results_count == 3);
  std::set<uint32_t> blocks;
  for (uint32_t i = 0; i < Header().search_results_count; ++i) {
    CHECK(Result(i).contexts_count == 1);
    CHECK(Result(i).properties_count == 2);
    CHECK(Result(i).contexts_ptr % 4 == 0);
    CHECK(Result(i).properties_ptr % 4 == 0);
    CHECK(InBuffer(Result(i).contexts_ptr, 8, kBufferSize));
    CHECK(InBuffer(Result(i).properties_ptr, 48, kBufferSize));
    blocks.insert(Result(i).contexts_ptr);
    blocks.insert(Result(i).properties_ptr);
  }
  CHECK(blocks.size() == 6);
  CHECK(UntouchedFrom(kBuffer + kBufferSize));

  // A room that closed between the search and its details is left out.
  {
    std::lock_guard<std::mutex> lock(server.mutex);
    server.answers["GET " + kSessionsPath + "/8000000000000002"] =
        Json(404, R"({"statusCode":404})");
  }
  ResetTestMemory();
  CHECK(Search() == X_ERROR_SUCCESS);
  CHECK(Header().search_results_count == 2);
  CHECK(Result(1).properties_count == 2);
}

void TestBufferSmallerThanTheResults() {
  const auto room = HostRoom();
  PowerOnAfter(kGuest);
  constexpr uint32_t kOne = sizeof(XSESSION_SEARCHRESULT_HEADER) +
                            sizeof(XSESSION_SEARCHRESULT);
  // No room for the result; then for the result but not what comes with it.
  for (const uint32_t size : {8u, kOne - 1, kOne, kOne + 8u}) {
    ResetTestMemory();
    CHECK(Search(size) == X_ONLINE_E_SESSION_INSUFFICIENT_BUFFER);
    CHECK(Header().search_results_count == 0);
    CHECK(UntouchedFrom(kBuffer + size));
  }
  ResetTestMemory();
  CHECK(Search(7) == X_ERROR_INVALID_PARAMETER);
  CHECK(UntouchedFrom(kBuffer));
  // Context, two properties and the name.
  constexpr uint32_t kFull = kOne + 8 + 2 * sizeof(xam::XUSER_PROPERTY) + 10;
  ResetTestMemory();
  CHECK(Search(kFull) == X_ERROR_SUCCESS);
  CHECK(Header().search_results_count == 1);
  CHECK(UntouchedFrom(kBuffer + kFull));
}

void TestRoomThatIsGone() {
  const auto room = HostRoom();
  PowerOnAfter(kGuest);
  {
    std::lock_guard<std::mutex> lock(server.mutex);
    server.sessions.clear();
  }
  ResetTestMemory();
  CHECK(SearchById(room->info.sessionID) == X_ERROR_SUCCESS);
  CHECK(Header().search_results_count == 0);
  CHECK(Header().search_results_ptr == 0);
  CHECK(UntouchedFrom(kBuffer + kBufferSize));
  CHECK(Live().SessionDetails(0xAE00000000000001)->HostAddress().empty());
}

void Answer(const std::string& line, int32_t status, std::string_view body) {
  std::lock_guard<std::mutex> lock(server.mutex);
  server.answers[line] = Json(status, body);
}

constexpr const char* kBadBodies[] = {
    "",
    "{",
    "7",
    "null",
    "[]",
    "{}",
    R"("text")",
    R"({"properties":5})",
    R"({"properties":[1,null,{},"","!!!","AAAA"]})",
    R"({"message":["a","b"],"error":5,"statusCode":"404"})",
    R"({"id":5,"xuid":{},"title":1,"mediaId":[],"version":null,"flags":"x",)"
    R"("publicSlotsCount":-1,"privateSlotsCount":1.5,"userIndex":"0",)"
    R"("hostAddress":7,"macAddress":false,"port":"36000",)"
    R"("openPublicSlotsCount":{},"openPrivateSlotsCount":"2",)"
    R"("filledPublicSlotsCount":null,"filledPrivateSlotsCount":[],)"
    R"("players":5})",
    R"({"players":[1,null,"x",{"xuid":5,"machineId":1,"hostAddress":2,)"
    R"("gamertag":3,"macAddress":4,"sessionId":5,"port":"6","settings":7}]})",
    R"([1,null,{},{"id":5},{"id":"zz","hostAddress":9}])",
};

void TestBadAnswers() {
  const auto room = HostRoom();
  PowerOnAfter(kGuest);
  const std::string id = fmt::format(
      "{:016x}", XNKIDtoUint64(const_cast<XNKID*>(&room->info.sessionID)));
  const std::string details = "GET " + kSessionsPath + "/" + id;
  for (const int32_t status : {200, 400}) {
    for (const char* body : kBadBodies) {
      // The properties of a room that is there.
      Answer(details + "/properties/0", status, body);
      ResetTestMemory();
      CHECK(Search() == X_ERROR_SUCCESS);
      CHECK(Header().search_results_count == 1);
      CHECK(Result(0).contexts_count == 0 && Result(0).contexts_ptr == 0);
      CHECK(Result(0).properties_count == 0 && Result(0).properties_ptr == 0);
      {
        std::lock_guard<std::mutex> lock(server.mutex);
        server.answers.clear();
      }
      // The room itself.
      Answer(details, status, body);
      ResetTestMemory();
      CHECK(Search() == X_ERROR_SUCCESS);
      CHECK(Header().search_results_count == 0);
      CHECK(UntouchedFrom(kBuffer + kBufferSize));
      Live().SessionDetails(1);
      // The list.
      Answer("POST " + kSessionsPath + "/search", status + 1, body);
      ResetTestMemory();
      CHECK(Search() == X_ERROR_SUCCESS);
      CHECK(Header().search_results_count == 0);
      CHECK(UntouchedFrom(kBuffer + kBufferSize));
      {
        std::lock_guard<std::mutex> lock(server.mutex);
        server.answers.clear();
      }
    }
  }
  // A room that came without its slots or its port is still a room.
  Answer(details, 200, R"({"id":")" + id + R"(","hostAddress":"203.0.113.10"})");
  ResetTestMemory();
  CHECK(Search() == X_ERROR_SUCCESS);
  CHECK(Header().search_results_count == 1);
  CHECK(Result(0).open_public_slots == 0);
  CHECK(Result(0).info.hostAddress.wPortOnline == 0);
}

// Regression: two devices behind the same NAT/Wi-Fi share a public IP; the
// second device powering on must delete only its own MAC's sessions.
void TestSamePublicIpDoesNotWipeOtherMacSession() {
  const auto room = HostRoom();
  Console same_ip_guest = kGuest;
  same_ip_guest.address = kHost.address;
  PowerOn(same_ip_guest);
  ResetTestMemory();
  CHECK(Search() == X_ERROR_SUCCESS);
  CHECK(Header().search_results_count == 1);
  if (Header().search_results_count == 1) {
    CheckRoom(Result(0), room->info, kBufferSize);
  }
}

// Regression: SessionObjectJSON openPrivateSlotsCount must not clobber openPublicSlotsCount.
void TestSessionOpenPrivateSlotsCount() {
  xe::kernel::SessionObjectJSON obj;
  CHECK(obj.BaseObjectJSON::Deserialize(
      R"({"id":"8000000000000010","publicSlotsCount":4,"privateSlotsCount":6,)"
      R"("openPublicSlotsCount":3,"openPrivateSlotsCount":5})"));
  CHECK(obj.PublicSlotsCount() == 4);
  CHECK(obj.PrivateSlotsCount() == 6);
  CHECK(obj.OpenPublicSlotsCount() == 3);
  CHECK(obj.OpenPrivateSlotsCount() == 5);
}

// Regression: PRESENCE | PEER_NETWORK lobby (without MATCHMAKING, e.g. GoW3 squad)
// must preserve slot counts in GetSessionDetails instead of zeroing them.
void TestPresenceLobbyPreservesSlotsInDetails() {
  {
    std::lock_guard<std::mutex> lock(server.mutex);
    server.answers.clear();
    server.sessions.clear();
  }
  ResetTestMemory();
  PowerOn(kHost);
  XSession lobby(kernel_state());
  constexpr uint32_t kSquadFlags = HOST | PRESENCE | PEER_NETWORK;
  CHECK(lobby.CreateSession(0, 4, 2, kSquadFlags, 0x100, 0x200) ==
        X_ERROR_SUCCESS);
  kernel_state()->RunDispatched();
  constexpr uint32_t kSizeAddress = 0x320;
  *TestMemory()->TranslateVirtual<xe::be<uint32_t>*>(kSizeAddress) =
      uint32_t(sizeof(XSESSION_LOCAL_DETAILS));
  XGI_SESSION_DETAILS req = {};
  req.details_buffer_size = kSizeAddress;
  req.session_details_ptr = kBuffer;
  CHECK(lobby.GetSessionDetails(&req) == X_ERROR_SUCCESS);
  CHECK(UntouchedFrom(kBuffer + sizeof(XSESSION_LOCAL_DETAILS)));
  const auto* details =
      TestMemory()->TranslateVirtual<XSESSION_LOCAL_DETAILS*>(kBuffer);
  CHECK(details->MaxPublicSlots == 4);
  CHECK(details->MaxPrivateSlots == 2);
  CHECK(details->AvailablePublicSlots == 4);
  CHECK(details->AvailablePrivateSlots == 2);
}

// Regression: XLiveAPI::GetStatusJson emits valid escaped JSON with config_ready=true.
void TestStatusJsonEscapedAndConfigReady() {
  PowerOn(kHost);
  const std::string api_address = cvars::api_address;
  cvars::api_address = "http://192.0.2.1/\"a\\b\"/";
  const std::string expected = Live().GetApiAddress();
  const std::string json_str = Live().GetStatusJson();
  cvars::api_address = api_address;
  CHECK(expected.find('"') != std::string::npos);
  CHECK(expected.find('\\') != std::string::npos);
  rapidjson::Document doc;
  doc.Parse(json_str.c_str());
  CHECK(!doc.HasParseError());
  CHECK(doc.IsObject());
  if (!doc.IsObject()) {
    return;
  }
  CHECK(doc.HasMember("api_address") && doc["api_address"].IsString() &&
        doc["api_address"].GetString() == expected);
  CHECK(doc.HasMember("config_ready") && doc["config_ready"].IsBool() &&
        doc["config_ready"].GetBool());
}

// ---- The other players, a page at a time ----

constexpr uint32_t kTask = 0x400, kArguments = 0x500, kValues = 0x800;
constexpr uint32_t kSizeResult = 0x900, kHandleResult = 0x904;
constexpr uint32_t kPeers = 0x1000;

// Calls XLiveBase with |arguments|: the addresses of what it is given.
X_HRESULT CallLiveBase(uint32_t message, std::vector<uint32_t> arguments) {
  static xam::apps::XLiveBaseApp app(kernel_state());
  std::memset(TestMemory()->TranslateVirtual(kTask), 0, 0x100);
  auto* list = TestMemory()->TranslateVirtual<X_ARGUMENT_LIST*>(kArguments);
  std::memset(list, 0, sizeof(*list));
  for (size_t i = 0; i < arguments.size(); ++i) {
    list->entry[i].argument_value_ptr = arguments[i];
  }
  list->argument_count = uint32_t(arguments.size());
  last_object = nullptr;
  uint32_t extended_error = 0;
  return app.ExecuteDispatchMessage(message, kTask, kArguments,
                                    &extended_error);
}
// Where the title has |value|.
uint32_t Value(uint32_t slot, uint32_t value) {
  *TestMemory()->TranslateVirtual<xe::be<uint32_t>*>(kValues + slot * 4) =
      value;
  return kValues + slot * 4;
}

// What the enumerator the title just got gives it in each call, by XUID.
template <typename T>
std::vector<std::vector<uint64_t>> Pages() {
  auto* const enumerator = static_cast<XEnumerator*>(last_object);
  const uint32_t size =
      *TestMemory()->TranslateVirtual<xe::be<uint32_t>*>(kSizeResult);
  std::vector<uint8_t> buffer(size);
  std::vector<std::vector<uint64_t>> pages;
  uint32_t count = 0;
  while (pages.size() < 100 &&
         enumerator->WriteItems(buffer.data(), size, &count) ==
             X_ERROR_SUCCESS) {
    std::vector<uint64_t>& page = pages.emplace_back();
    for (uint32_t i = 0; i < count; ++i) {
      page.push_back(reinterpret_cast<const T*>(buffer.data())[i].xuid);
    }
  }
  return pages;
}

using XuidPages = std::vector<std::vector<uint64_t>>;

XuidPages PresencePages(uint32_t peers, uint32_t start, uint32_t page_size) {
  ResetTestMemory();
  for (uint32_t i = 0; i < peers; ++i) {
    TestMemory()->TranslateVirtual<xe::be<uint64_t>*>(kPeers)[i] = i + 1;
  }
  CHECK(CallLiveBase(0x00058019,
                     {Value(0, 0), Value(1, peers), kPeers, Value(2, start),
                      Value(3, page_size), kSizeResult, kHandleResult}) ==
        X_E_SUCCESS);
  CHECK(last_object != nullptr);
  return last_object ? Pages<X_ONLINE_PRESENCE>() : XuidPages{};
}

// The title asks for its address before the server has told the public one.
void TestAddressOnXboxLiveWithSystemLinkOn() {
  KernelState* const state = kernel_state();
  auto api = std::move(state->xbox_live_api);
  const auto mode = cvars::network_mode;
  systemlink::enabled = true;
  systemlink::starts = 0;
  XNADDR address = {};

  cvars::network_mode = NETWORK_MODE::XBOXLIVE;
  XLiveAPI::IpGetConsoleXnAddr(&address);
  CHECK(systemlink::starts == 0);
  CHECK(address.ina.s_addr == 0);
  state->xbox_live_api = std::make_unique<XLiveAPI>();
  XLiveAPI::IpGetConsoleXnAddr(&address);
  CHECK(systemlink::starts == 0);
  CHECK(address.ina.s_addr != htonl(0x0A000002u));

  state->xbox_live_api.reset();
  cvars::network_mode = NETWORK_MODE::LAN;
  XLiveAPI::IpGetConsoleXnAddr(&address);
  CHECK(systemlink::starts == 1);
  CHECK(address.ina.s_addr == htonl(0x0A000002u));

  systemlink::enabled = false;
  cvars::network_mode = mode;
  state->xbox_live_api = std::move(api);
}

void TestPresenceIsGivenAPageAtATime() {
  PowerOn(kHost);
  CHECK((PresencePages(5, 0, 2) == XuidPages{{1, 2}, {3, 4}, {5}}));
  CHECK((PresencePages(5, 3, 1) == XuidPages{{4}, {5}}));
  CHECK((PresencePages(3, 0, 0) == XuidPages{{1, 2, 3}}));
  CHECK((PresencePages(3, 1, 100) == XuidPages{{2, 3}}));
  CHECK(PresencePages(3, 3, 2).empty());
  CHECK(CallLiveBase(0x00058019,
                     {Value(0, 0), Value(1, 3), kPeers, Value(2, 4),
                      Value(3, 2), kSizeResult, kHandleResult}) ==
        X_E_INVALIDARG);
}

XuidPages FriendPages(uint32_t start, uint32_t page_size) {
  ResetTestMemory();
  CHECK(CallLiveBase(0x00058020, {Value(0, 0), Value(1, start),
                                  Value(2, page_size), kSizeResult,
                                  kHandleResult}) == X_E_SUCCESS);
  CHECK(last_object != nullptr);
  return last_object ? Pages<X_ONLINE_FRIEND>() : XuidPages{};
}

void TestFriendsAreGivenAPageAtATime() {
  PowerOn(kHost);
  auto& friends = kernel_state()->friends_manager()->friends;
  for (uint64_t xuid = 1; xuid <= 5; ++xuid) {
    friends.emplace_back().xuid = xuid;
  }
  CHECK((FriendPages(0, 2) == XuidPages{{1, 2}, {3, 4}, {5}}));
  CHECK((FriendPages(3, 1) == XuidPages{{4}, {5}}));
  CHECK((FriendPages(0, 100) == XuidPages{{1, 2, 3, 4, 5}}));
  CHECK(FriendPages(5, 2).empty());
  friends.clear();
}

// A title that wants only the state, or only the session, gives no address for
// the other.
void TestPresenceStateWithoutAnAddress() {
  PowerOn(kHost);
  constexpr uint32_t kState = 0x910, kSession = 0x920;
  const auto ask = [](uint32_t state, uint32_t session) {
    ResetTestMemory();
    *TestMemory()->TranslateVirtual<xe::be<uint64_t>*>(kPeers) = 0x42;
    CHECK(CallLiveBase(0x0005801C, {kPeers, state, session}) == X_E_SUCCESS);
    CHECK(test_guest_memory[0] == 0xCD && test_guest_memory[7] == 0xCD);
  };
  const auto state = [] {
    return TestMemory()->TranslateVirtual<xe::be<uint32_t>*>(kState)->get();
  };
  ask(kState, kSession);
  CHECK(state() == 0x42 && test_guest_memory[kSession] == 0xAB);
  ask(kState, 0);
  CHECK(state() == 0x42 && test_guest_memory[kSession] == 0xCD);
  ask(0, kSession);
  CHECK(state() == 0xCDCDCDCD && test_guest_memory[kSession] == 0xAB);
}

// ---- Registering a ranked session ----

void TestArbitrationInTheTitlesMemory() {
  {
    std::lock_guard<std::mutex> lock(server.mutex);
    server.answers.clear();
    server.sessions.clear();
  }
  ResetTestMemory();
  PowerOn(kHost);
  XSession session(kernel_state());
  CHECK(session.CreateSession(0, 2, 1,
                              HOST | PRESENCE | STATS | MATCHMAKING |
                                  PEER_NETWORK | ARBITRATION,
                              0x100, 0x200) == X_ERROR_SUCCESS);
  kernel_state()->RunDispatched();
  Answer(fmt::format("GET {}/{:016x}/arbitration", kSessionsPath,
                     session.GetSessionID()),
         200,
         R"({"totalPlayers":2,"machines":[{"id":"0011223344556677",)"
         R"("players":[{"xuid":"0009000000000A01"},)"
         R"({"xuid":"0009000000000B02"}]}]})");

  // Address 0 is no place for the results, though it translates to one.
  XGI_SESSION_ARBITRATION request = {};
  CHECK(session.RegisterArbitration(&request) == X_E_INVALIDARG);
  CHECK(test_guest_memory[0] == 0xCD && test_guest_memory[7] == 0xCD);

  request.results_ptr = 0x340;
  CHECK(session.RegisterArbitration(&request) == X_ERROR_SUCCESS);
  const auto* results =
      TestMemory()->TranslateVirtual<XSESSION_REGISTRATION_RESULTS*>(0x340);
  CHECK(results->registrants_count == 1);
  const auto* machine = TestMemory()->TranslateVirtual<XSESSION_REGISTRANT*>(
      results->registrants_ptr);
  CHECK(machine->num_users == 2);
  constexpr uint8_t kMachine[] = {0x00, 0x11, 0x22, 0x33,
                                  0x44, 0x55, 0x66, 0x77};
  CHECK(!std::memcmp(&machine->machine_id, kMachine, sizeof(kMachine)));
  constexpr uint8_t kXuids[] = {0, 9, 0, 0, 0, 0, 0x0A, 0x01,
                                0, 9, 0, 0, 0, 0, 0x0B, 0x02};
  CHECK(!std::memcmp(TestMemory()->TranslateVirtual(machine->users_ptr), kXuids,
                     sizeof(kXuids)));
}

// ---- Who leaves a ranked session ----

constexpr uint64_t kPlayer = 0x0009000000000B01;
constexpr uint64_t kOtherPlayer = 0x0009000000000B02;

struct RankedRoom {
  explicit RankedRoom(uint32_t flags = HOST | PRESENCE | STATS | MATCHMAKING |
                                       PEER_NETWORK | ARBITRATION) {
    {
      std::lock_guard<std::mutex> lock(server.mutex);
      server.answers.clear();
      server.sessions.clear();
    }
    ResetTestMemory();
    PowerOn(kHost);
    CHECK(session.CreateSession(0, 2, 1, flags, 0x100, 0x200) ==
          X_ERROR_SUCCESS);
    kernel_state()->RunDispatched();
  }

  XGI_SESSION_MANAGE Players(uint64_t xuid, bool is_private) {
    *TestMemory()->TranslateVirtual<xe::be<uint64_t>*>(0x300) = xuid;
    *TestMemory()->TranslateVirtual<xe::be<uint32_t>*>(0x320) = is_private;
    XGI_SESSION_MANAGE request = {};
    request.array_count = 1;
    request.xuid_array_ptr = 0x300;
    request.private_slots_array_ptr = 0x320;
    return request;
  }
  void Join(uint64_t xuid, bool is_private = false) {
    XGI_SESSION_MANAGE request = Players(xuid, is_private);
    CHECK(session.JoinSession(&request) == X_ERROR_SUCCESS);
    kernel_state()->RunDispatched();
  }
  void Leave(uint64_t xuid) {
    XGI_SESSION_MANAGE request = Players(xuid, false);
    CHECK(session.LeaveSession(&request) == X_ERROR_SUCCESS);
    kernel_state()->RunDispatched();
  }
  void Register() {
    XGI_SESSION_ARBITRATION request = {};
    request.results_ptr = 0x340;
    CHECK(session.RegisterArbitration(&request) == X_ERROR_SUCCESS);
  }
  void Start() {
    XGI_SESSION_STATE request = {};
    CHECK(session.StartSession(&request) == X_ERROR_SUCCESS);
  }
  void End() {
    XGI_SESSION_STATE request = {};
    CHECK(session.EndSession(&request) == X_ERROR_SUCCESS);
    kernel_state()->RunDispatched();
  }

  // The members, and the slots left to the public and to the invited.
  bool Has(uint32_t members, uint32_t public_slots, uint32_t private_slots) {
    XGI_SESSION_DETAILS request = {};
    request.details_buffer_size = kBufferSize;
    request.session_details_ptr = kBuffer;
    *TestMemory()->TranslateVirtual<xe::be<uint32_t>*>(kBufferSize) =
        kBufferSize;
    CHECK(session.GetSessionDetails(&request) == X_ERROR_SUCCESS);
    const auto* details =
        TestMemory()->TranslateVirtual<XSESSION_LOCAL_DETAILS*>(kBuffer);
    return details->ActualMemberCount == members &&
           details->AvailablePublicSlots == public_slots &&
           details->AvailablePrivateSlots == private_slots;
  }
  // The server heard of |count| departures.
  bool Told(size_t count) {
    return server.Count(fmt::format("POST title/{:08X}/sessions/{:016x}/leave",
                                    kTitleId, session.GetSessionID())) == count;
  }

  XSession session{kernel_state()};
};

// Before the game there are no statistics to keep someone for.
void TestLeavingTheLobbyOfARankedSession() {
  RankedRoom room;
  for (int i = 0; i < 3; ++i) {
    room.Join(kPlayer);
    room.Join(kOtherPlayer, true);
    CHECK(room.Has(2, 1, 0));
    room.Leave(kPlayer);
    CHECK(room.Has(1, 2, 0));
    room.Leave(kOtherPlayer);
    CHECK(room.Has(0, 2, 1));
  }
  CHECK(room.Told(6));
}

// During it they are kept, slot and all, until its results are in.
void TestLeavingARankedGame() {
  RankedRoom room;
  room.Join(kPlayer);
  room.Join(kOtherPlayer, true);
  room.Register();
  room.Leave(kPlayer);
  CHECK(room.Has(2, 1, 0));
  room.Start();
  room.Leave(kOtherPlayer);
  room.Leave(kOtherPlayer);
  // No one can take a slot of a ranked game that started.
  CHECK(room.Has(2, 0, 0));
  CHECK(room.Told(0));
  room.End();
  CHECK(room.Has(0, 2, 1));
  CHECK(room.Told(1));
  room.Join(kPlayer);
  CHECK(room.Has(1, 1, 1));
}

// Who came back is not one of those the end of the game lets go.
void TestComingBackToARankedGame() {
  RankedRoom room;
  room.Join(kPlayer);
  room.Register();
  room.Leave(kPlayer);
  room.Join(kPlayer);
  CHECK(room.Has(1, 1, 1));
  room.Start();
  room.End();
  CHECK(room.Has(1, 1, 1));
  CHECK(room.Told(0));
}

void TestLeavingAGameThatIsNotRanked() {
  RankedRoom room(HOST | PRESENCE | STATS | MATCHMAKING | PEER_NETWORK);
  room.Join(kPlayer);
  room.Start();
  room.Leave(kPlayer);
  CHECK(room.Has(0, 2, 1));
  CHECK(room.Told(1));
}

#if !defined(__ANDROID__)
// Closing the app doesn't wait for a server that doesn't answer, not even for the
// requests that were about to go out, and nothing goes out afterwards.
void TestShutdownDoesNotWaitForTheNetwork() {
  constexpr int kWorkers = 4;
  FakeJavaNetwork& network = fake_java_network;
  network.time_to_dispatcher = 200ms;
  std::vector<std::thread> threads;
  for (int i = 0; i < kWorkers + 3; ++i) {
    threads.emplace_back([] { HostHttpClient::Delete("http://192.0.2.1/"); });
  }
  {
    std::unique_lock<std::mutex> lock(network.mutex);
    CHECK(network.changed.wait_for(lock, 5s,
                                   [&] { return network.inside == kWorkers; }));
  }
  // The others get in the queue behind them.
  std::this_thread::sleep_for(50ms);

  const auto start = std::chrono::steady_clock::now();
  HostHttpClient::Shutdown();
  for (std::thread& thread : threads) {
    thread.join();
  }
  CHECK(std::chrono::steady_clock::now() - start < 2s);
  CHECK(HostHttpClient::Get("http://192.0.2.1/", 0).has_error());
  CHECK(!HostHttpClient::Heartbeat("http://192.0.2.1/"));
  HostHttpClient::CancelAll();
  HostHttpClient::Shutdown();
  std::lock_guard<std::mutex> lock(network.mutex);
  CHECK(network.started == kWorkers);
  CHECK(network.inside == 0);
}
#endif

}  // namespace

int main() {
  // Otherwise the first console probes from a thread of its own.
  net::NatTraversalService::Instance().ProbeNat();
  TestRouterOpensThePortsOfTheSockets();
  TestPortsThatAreNotPorts();
  TestNumbersOutOfRange();
  TestPortOffsetWithoutSystemLink();
  TestNoRoom();
  TestOtherConsoleFindsTheRoom();
  TestSeveralRooms();
  TestBufferSmallerThanTheResults();
  TestRoomThatIsGone();
  TestBadAnswers();
  TestSamePublicIpDoesNotWipeOtherMacSession();
  TestSessionOpenPrivateSlotsCount();
  TestPresenceLobbyPreservesSlotsInDetails();
  TestStatusJsonEscapedAndConfigReady();
  TestAddressOnXboxLiveWithSystemLinkOn();
  TestPresenceIsGivenAPageAtATime();
  TestFriendsAreGivenAPageAtATime();
  TestPresenceStateWithoutAnAddress();
  TestArbitrationInTheTitlesMemory();
  TestLeavingTheLobbyOfARankedSession();
  TestLeavingARankedGame();
  TestComingBackToARankedGame();
  TestLeavingAGameThatIsNotRanked();
#if !defined(__ANDROID__)
  TestShutdownDoesNotWaitForTheNetwork();
#endif
  kernel_state()->xbox_live_api.reset();
  if (failures) {
    std::fprintf(stderr, "falhas: %d\n", failures);
    return 1;
  }
  std::printf("v060_live_sessions_test: PASS\n");
  return 0;
}
