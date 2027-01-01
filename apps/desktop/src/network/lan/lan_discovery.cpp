#include "lan_discovery.h"

#if defined(__APPLE__)
#include <TargetConditionals.h>
#endif

#if !defined(__ANDROID__) && !defined(__OHOS__) && \
    !(defined(__APPLE__) && TARGET_OS_IPHONE)

#include <asio/io_context.hpp>
#include <asio/ip/address.hpp>
#include <asio/ip/multicast.hpp>
#include <asio/ip/udp.hpp>
#include <asio/steady_timer.hpp>

#include <algorithm>
#include <array>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cstring>
#include <map>
#include <memory>
#include <mutex>
#include <nlohmann/json.hpp>
#include <thread>

#ifdef _WIN32
#include <windows.h>
#else
#include <unistd.h>
#endif

namespace crossdesk::lan {
namespace {

constexpr uint16_t kMdnsPort = 5353;
constexpr char kMdnsGroupV4[] = "224.0.0.251";
constexpr uint16_t kDiscoveryUdpPort = 52889;
constexpr char kServiceType[] = "_crossdesk._tcp.local";
constexpr size_t kMaxUdpProbeSize = 256;
constexpr size_t kMaxRateLimitEntries = 256;
constexpr auto kProbeMinInterval = std::chrono::milliseconds(500);
constexpr uint32_t kDefaultTtl = 120;

std::string CurrentPlatformString() {
#if defined(_WIN32)
  return "windows";
#elif defined(__APPLE__)
  return "macos";
#elif defined(__linux__)
  return "linux";
#else
  return "unknown";
#endif
}

std::string SanitizeDnsLabel(std::string input, const std::string& fallback) {
  std::string out;
  out.reserve(input.size());
  for (unsigned char c : input) {
    if (std::isalnum(c) || c == '-') {
      out.push_back(static_cast<char>(c));
    } else if (c == ' ' || c == '_' || c == '.') {
      if (!out.empty() && out.back() != '-') out.push_back('-');
    }
    if (out.size() >= 48) break;
  }
  while (!out.empty() && out.back() == '-') out.pop_back();
  while (!out.empty() && out.front() == '-') out.erase(out.begin());
  return out.empty() ? fallback : out;
}

std::string TruncateUtf8(const std::string& s, size_t max_bytes) {
  if (s.size() <= max_bytes) return s;
  size_t len = max_bytes;
  while (len > 0 && (static_cast<unsigned char>(s[len]) & 0xC0) == 0x80) --len;
  return s.substr(0, len);
}

std::string DetectHostName() {
  char buf[256] = {};
#ifdef _WIN32
  DWORD size = sizeof(buf) - 1;
  if (GetComputerNameA(buf, &size) && size > 0) return std::string(buf, size);
#else
  if (gethostname(buf, sizeof(buf) - 1) == 0) {
    buf[sizeof(buf) - 1] = '\0';
    if (buf[0] != '\0') return std::string(buf);
  }
#endif
  return "CrossDesk";
}

void AppendDnsName(std::vector<uint8_t>& pkt, const std::string& name) {
  size_t start = 0;
  while (start < name.size()) {
    size_t dot = name.find('.', start);
    if (dot == std::string::npos) dot = name.size();
    size_t label_len = std::min<size_t>(dot - start, 63);
    if (label_len == 0) break;
    pkt.push_back(static_cast<uint8_t>(label_len));
    pkt.insert(pkt.end(), name.begin() + static_cast<std::ptrdiff_t>(start),
               name.begin() + static_cast<std::ptrdiff_t>(start + label_len));
    start = dot + 1;
  }
  pkt.push_back(0);
}

void AppendU16(std::vector<uint8_t>& pkt, uint16_t v) {
  pkt.push_back(static_cast<uint8_t>((v >> 8) & 0xFF));
  pkt.push_back(static_cast<uint8_t>(v & 0xFF));
}

void AppendU32(std::vector<uint8_t>& pkt, uint32_t v) {
  pkt.push_back(static_cast<uint8_t>((v >> 24) & 0xFF));
  pkt.push_back(static_cast<uint8_t>((v >> 16) & 0xFF));
  pkt.push_back(static_cast<uint8_t>((v >> 8) & 0xFF));
  pkt.push_back(static_cast<uint8_t>(v & 0xFF));
}

void AppendRecordHeader(std::vector<uint8_t>& pkt, const std::string& name,
                        uint16_t type, uint16_t cls, uint32_t ttl,
                        uint16_t rdlen) {
  AppendDnsName(pkt, name);
  AppendU16(pkt, type);
  AppendU16(pkt, cls);
  AppendU32(pkt, ttl);
  AppendU16(pkt, rdlen);
}

std::string ReadDnsName(const uint8_t* data, size_t size, size_t& offset) {
  std::string out;
  size_t jumps = 0;
  size_t cur = offset;
  bool jumped = false;
  while (cur < size && jumps < 16) {
    uint8_t len = data[cur];
    if (len == 0) {
      if (!jumped) offset = cur + 1;
      return out;
    }
    if ((len & 0xC0) == 0xC0) {
      if (cur + 1 >= size) return {};
      size_t ptr = ((static_cast<size_t>(len & 0x3F)) << 8) | data[cur + 1];
      if (!jumped) offset = cur + 2;
      cur = ptr;
      jumped = true;
      ++jumps;
      continue;
    }
    if (len > 63 || cur + 1 + len > size) return {};
    if (out.size() + (out.empty() ? 0 : 1) + len > 255) return {};
    if (!out.empty()) out.push_back('.');
    out.append(reinterpret_cast<const char*>(data + cur + 1), len);
    cur += 1 + len;
    if (!jumped) offset = cur;
  }
  return {};
}

std::string ToLowerAscii(std::string s) {
  std::transform(s.begin(), s.end(), s.begin(), [](unsigned char c) {
    return static_cast<char>(std::tolower(c));
  });
  return s;
}

bool SameSignature(const DiscoveryInfo& a, const DiscoveryInfo& b) {
  if (a.enabled != b.enabled || a.port != b.port || a.host_name != b.host_name ||
      a.platform != b.platform || a.fingerprint_prefix != b.fingerprint_prefix ||
      a.device_id_hash != b.device_id_hash ||
      a.interfaces.size() != b.interfaces.size()) {
    return false;
  }
  for (size_t i = 0; i < a.interfaces.size(); ++i) {
    if (a.interfaces[i].address != b.interfaces[i].address) return false;
  }
  return true;
}

bool IsUsableLanV4(const asio::ip::address& addr) {
  if (!addr.is_v4()) return false;
  const auto v4 = addr.to_v4();
  return !v4.is_loopback() && !v4.is_unspecified() && !v4.is_multicast();
}

bool IsUsableLanV6(const asio::ip::address& addr) {
  if (!addr.is_v6()) return false;
  const auto v6 = addr.to_v6();
  return !v6.is_loopback() && !v6.is_unspecified() && !v6.is_multicast() &&
         !v6.is_link_local() && !v6.is_v4_mapped();
}

std::vector<uint8_t> BuildMdnsResponse(const DiscoveryInfo& info, uint32_t ttl,
                                       bool include_records) {
  const std::string host_display =
      info.host_name.empty() ? DetectHostName() : info.host_name;
  const std::string platform =
      info.platform.empty() ? CurrentPlatformString() : info.platform;
  const std::string suffix = info.fingerprint_prefix.size() >= 6
                                 ? info.fingerprint_prefix.substr(0, 6)
                                 : "local";
  const std::string safe_label =
      SanitizeDnsLabel(host_display, "CrossDesk") + "-" + suffix;
  const std::string instance_name = safe_label + "." + kServiceType;
  const std::string host_fqdn = safe_label + ".local";

  std::vector<uint8_t> pkt;
  pkt.reserve(512);
  // Header: ID=0, Flags=0x8400 (QR=1, AA=1)
  AppendU16(pkt, 0);
  AppendU16(pkt, 0x8400);
  AppendU16(pkt, 0);  // QDCOUNT
  uint16_t ancount = 0;
  AppendU16(pkt, 0);  // ANCOUNT placeholder (offset 6)
  AppendU16(pkt, 0);  // NSCOUNT
  AppendU16(pkt, 0);  // ARCOUNT placeholder (offset 10)

  // PTR record: _crossdesk._tcp.local -> <instance>
  {
    std::vector<uint8_t> rdata;
    AppendDnsName(rdata, instance_name);
    AppendRecordHeader(pkt, kServiceType, 12 /*PTR*/, 1 /*IN*/, ttl,
                       static_cast<uint16_t>(rdata.size()));
    pkt.insert(pkt.end(), rdata.begin(), rdata.end());
    ++ancount;
  }

  uint16_t arcount = 0;
  if (include_records) {
    // SRV record: <instance> -> <host_fqdn>:<port>
    {
      std::vector<uint8_t> rdata;
      AppendU16(rdata, 0);  // priority
      AppendU16(rdata, 0);  // weight
      AppendU16(rdata, info.port);
      AppendDnsName(rdata, host_fqdn);
      AppendRecordHeader(pkt, instance_name, 33 /*SRV*/, 0x8001 /*IN+flush*/,
                         ttl, static_cast<uint16_t>(rdata.size()));
      pkt.insert(pkt.end(), rdata.begin(), rdata.end());
      ++arcount;
    }

    // TXT record: 仅广播最小公开元信息，绝不包含密码或明文设备 ID
    {
      std::vector<uint8_t> rdata;
      auto add_txt = [&](const std::string& kv) {
        std::string clipped = TruncateUtf8(kv, 200);
        if (clipped.empty()) return;
        rdata.push_back(static_cast<uint8_t>(clipped.size()));
        rdata.insert(rdata.end(), clipped.begin(), clipped.end());
      };
      add_txt("v=1");
      add_txt("plat=" + platform);
      if (!info.fingerprint_prefix.empty())
        add_txt("fp=" + info.fingerprint_prefix);
      if (!info.device_id_hash.empty()) add_txt("didh=" + info.device_id_hash);
      add_txt("host=" + TruncateUtf8(host_display, 64));
      AppendRecordHeader(pkt, instance_name, 16 /*TXT*/, 0x8001 /*IN+flush*/,
                         ttl, static_cast<uint16_t>(rdata.size()));
      pkt.insert(pkt.end(), rdata.begin(), rdata.end());
      ++arcount;
    }

    // A / AAAA records
    for (const auto& iface : info.interfaces) {
      asio::error_code ec;
      const auto addr = asio::ip::make_address(iface.address, ec);
      if (ec) continue;
      if (IsUsableLanV4(addr)) {
        const auto bytes = addr.to_v4().to_bytes();
        AppendRecordHeader(pkt, host_fqdn, 1 /*A*/, 0x8001, ttl, 4);
        pkt.insert(pkt.end(), bytes.begin(), bytes.end());
        ++arcount;
      } else if (IsUsableLanV6(addr)) {
        const auto bytes = addr.to_v6().to_bytes();
        AppendRecordHeader(pkt, host_fqdn, 28 /*AAAA*/, 0x8001, ttl, 16);
        pkt.insert(pkt.end(), bytes.begin(), bytes.end());
        ++arcount;
      }
    }
  }

  pkt[6] = static_cast<uint8_t>((ancount >> 8) & 0xFF);
  pkt[7] = static_cast<uint8_t>(ancount & 0xFF);
  pkt[10] = static_cast<uint8_t>((arcount >> 8) & 0xFF);
  pkt[11] = static_cast<uint8_t>(arcount & 0xFF);
  return pkt;
}

}  // namespace

struct LanDiscoveryResponder::Impl {
  std::mutex mutex;
  DiscoveryInfo info;
  bool started = false;

  asio::io_context io;
  asio::ip::udp::socket mdns_socket{io};
  asio::ip::udp::socket probe_socket{io};
  asio::steady_timer announce_timer{io};
  std::thread thread;
  std::atomic<bool> stopping{false};

  std::array<uint8_t, 1500> mdns_buf{};
  asio::ip::udp::endpoint mdns_sender;
  std::array<uint8_t, 512> probe_buf{};
  asio::ip::udp::endpoint probe_sender;
  std::map<std::string, std::chrono::steady_clock::time_point> rate_limit;
  std::chrono::steady_clock::time_point last_mdns_reply{};
  std::vector<std::string> joined_v4_ifaces;
  int announce_remaining = 0;

  void EnsureStartedLocked() {
    if (started) return;
    stopping = false;
    io.restart();

    // 1. mDNS 224.0.0.251:5353 监听（多播失败时不阻断 UDP 52889 兜底）
    asio::error_code ec;
    mdns_socket.open(asio::ip::udp::v4(), ec);
    if (!ec) {
      mdns_socket.set_option(asio::socket_base::reuse_address(true), ec);
#ifdef SO_REUSEPORT
      {
        int yes = 1;
        ::setsockopt(mdns_socket.native_handle(), SOL_SOCKET, SO_REUSEPORT,
                     &yes, sizeof(yes));
      }
#endif
      ec.clear();
      mdns_socket.bind(asio::ip::udp::endpoint(asio::ip::udp::v4(), kMdnsPort),
                       ec);
      if (!ec) {
        JoinInterfacesLocked();
        ReceiveMdns();
      } else {
        mdns_socket.close(ec);
      }
    }

    // 2. UDP 52889 探测响应兜底（防止路由器禁组播导致无法发现）
    ec.clear();
    probe_socket.open(asio::ip::udp::v4(), ec);
    if (!ec) {
      probe_socket.set_option(asio::socket_base::reuse_address(true), ec);
      ec.clear();
      probe_socket.bind(
          asio::ip::udp::endpoint(asio::ip::udp::v4(), kDiscoveryUdpPort), ec);
      if (!ec) {
        ReceiveProbe();
      } else {
        probe_socket.close(ec);
      }
    }

    if (!mdns_socket.is_open() && !probe_socket.is_open()) return;
    started = true;
    thread = std::thread([this] {
      try {
        io.run();
      } catch (...) {
      }
    });
  }

  void JoinInterfacesLocked() {
    if (!mdns_socket.is_open()) return;
    const auto group = asio::ip::make_address_v4(kMdnsGroupV4);
    for (const auto& iface_ip : joined_v4_ifaces) {
      asio::error_code ec;
      const auto addr = asio::ip::make_address_v4(iface_ip, ec);
      if (!ec) {
        mdns_socket.set_option(asio::ip::multicast::leave_group(group, addr),
                               ec);
      }
    }
    joined_v4_ifaces.clear();

    for (const auto& iface : info.interfaces) {
      asio::error_code ec;
      const auto addr = asio::ip::make_address(iface.address, ec);
      if (ec || !IsUsableLanV4(addr)) continue;
      mdns_socket.set_option(
          asio::ip::multicast::join_group(group, addr.to_v4()), ec);
      if (!ec) joined_v4_ifaces.push_back(addr.to_string());
    }
    if (joined_v4_ifaces.empty()) {
      asio::error_code ec;
      mdns_socket.set_option(asio::ip::multicast::join_group(group), ec);
    }
  }

  void SendMulticastAnnouncement(const DiscoveryInfo& snapshot, uint32_t ttl,
                                 bool include_records) {
    if (!mdns_socket.is_open()) return;
    const auto pkt = BuildMdnsResponse(snapshot, ttl, include_records);
    const asio::ip::udp::endpoint target(
        asio::ip::make_address_v4(kMdnsGroupV4), kMdnsPort);
    bool sent_any = false;
    for (const auto& iface : snapshot.interfaces) {
      asio::error_code ec;
      const auto addr = asio::ip::make_address(iface.address, ec);
      if (ec || !IsUsableLanV4(addr)) continue;
      mdns_socket.set_option(
          asio::ip::multicast::outbound_interface(addr.to_v4()), ec);
      if (ec) continue;
      mdns_socket.send_to(asio::buffer(pkt), target, 0, ec);
      if (!ec) sent_any = true;
    }
    if (!sent_any) {
      asio::error_code ec;
      mdns_socket.send_to(asio::buffer(pkt), target, 0, ec);
    }
  }

  void ScheduleAnnounce(int count) {
    announce_remaining = count;
    if (count <= 0) return;
    ScheduleNextAnnounce(std::chrono::milliseconds(50));
  }

  void ScheduleNextAnnounce(std::chrono::milliseconds delay) {
    announce_timer.expires_after(delay);
    announce_timer.async_wait([this](const asio::error_code& ec) {
      if (ec || stopping) return;
      DiscoveryInfo snapshot;
      {
        std::lock_guard<std::mutex> lock(mutex);
        snapshot = info;
      }
      if (!snapshot.enabled || snapshot.port == 0) return;
      SendMulticastAnnouncement(snapshot, kDefaultTtl, true);
      if (--announce_remaining > 0) {
        ScheduleNextAnnounce(std::chrono::milliseconds(1100));
      }
    });
  }

  void ReceiveMdns() {
    if (!mdns_socket.is_open() || stopping) return;
    mdns_socket.async_receive_from(
        asio::buffer(mdns_buf), mdns_sender,
        [this](const asio::error_code& ec, size_t n) {
          if (stopping || ec == asio::error::operation_aborted) return;
          if (!ec) HandleMdnsPacket(mdns_buf.data(), n);
          ReceiveMdns();
        });
  }

  void HandleMdnsPacket(const uint8_t* data, size_t n) {
    if (n < 12) return;
    const uint16_t flags = (static_cast<uint16_t>(data[2]) << 8) | data[3];
    if ((flags & 0x8000) != 0) return;  // 仅响应 Query，不响应 Response 防风暴
    const uint16_t qdcount = (static_cast<uint16_t>(data[4]) << 8) | data[5];
    if (qdcount == 0 || qdcount > 32) return;

    size_t offset = 12;
    bool match = false;
    for (uint16_t i = 0; i < qdcount; ++i) {
      const std::string qname = ToLowerAscii(ReadDnsName(data, n, offset));
      if (qname.empty() || offset + 4 > n) break;
      const uint16_t qtype =
          (static_cast<uint16_t>(data[offset]) << 8) | data[offset + 1];
      offset += 4;
      if ((qname == kServiceType || qname == "_services._dns-sd._udp.local") &&
          (qtype == 12 /*PTR*/ || qtype == 255 /*ANY*/)) {
        match = true;
        break;
      }
    }
    if (!match) return;

    // RFC 6762 §6: 全局响应冷却 >= 1s，防局域网多播放大风暴
    const auto now = std::chrono::steady_clock::now();
    if (last_mdns_reply.time_since_epoch().count() != 0 &&
        now - last_mdns_reply < std::chrono::milliseconds(1000)) {
      return;
    }
    last_mdns_reply = now;

    DiscoveryInfo snapshot;
    {
      std::lock_guard<std::mutex> lock(mutex);
      snapshot = info;
    }
    if (!snapshot.enabled || snapshot.port == 0) return;
    SendMulticastAnnouncement(snapshot, kDefaultTtl, true);
  }

  void ReceiveProbe() {
    if (!probe_socket.is_open() || stopping) return;
    probe_socket.async_receive_from(
        asio::buffer(probe_buf), probe_sender,
        [this](const asio::error_code& ec, size_t n) {
          if (stopping || ec == asio::error::operation_aborted) return;
          if (!ec) HandleProbePacket(probe_buf.data(), n, probe_sender);
          ReceiveProbe();
        });
  }

  void HandleProbePacket(const uint8_t* data, size_t n,
                         const asio::ip::udp::endpoint& sender) {
    if (n == 0 || n > kMaxUdpProbeSize) return;
    const auto now = std::chrono::steady_clock::now();
    const std::string key = sender.address().to_string();
    auto it = rate_limit.find(key);
    if (it != rate_limit.end() && now - it->second < kProbeMinInterval) return;

    nlohmann::json req;
    try {
      req = nlohmann::json::parse(data, data + n);
    } catch (...) {
      return;
    }
    if (!req.is_object() || req.value("crossdesk_discover", 0) != 1) return;

    if (rate_limit.size() >= kMaxRateLimitEntries) {
      for (auto ri = rate_limit.begin(); ri != rate_limit.end();) {
        if (now - ri->second >= std::chrono::seconds(5))
          ri = rate_limit.erase(ri);
        else
          ++ri;
      }
      if (rate_limit.size() >= kMaxRateLimitEntries) rate_limit.clear();
    }
    rate_limit[key] = now;

    DiscoveryInfo snapshot;
    {
      std::lock_guard<std::mutex> lock(mutex);
      snapshot = info;
    }
    if (!snapshot.enabled || snapshot.port == 0) return;

    const std::string host_display =
        snapshot.host_name.empty() ? DetectHostName() : snapshot.host_name;
    const std::string platform = snapshot.platform.empty()
                                     ? CurrentPlatformString()
                                     : snapshot.platform;
    nlohmann::json reply{
        {"crossdesk_peer", 1},
        {"v", 1},
        {"port", snapshot.port},
        {"host", TruncateUtf8(host_display, 64)},
        {"plat", platform},
        {"fp", snapshot.fingerprint_prefix},
        {"didh", snapshot.device_id_hash},
    };
    const std::string payload = reply.dump();
    asio::error_code ec;
    probe_socket.send_to(asio::buffer(payload), sender, 0, ec);
  }

  void StopInternal() {
    std::thread to_join;
    DiscoveryInfo goodbye;
    bool was_started = false;
    {
      std::lock_guard<std::mutex> lock(mutex);
      was_started = started;
      if (!was_started) return;
      goodbye = info;
      info.enabled = false;
      stopping = true;
      started = false;
      to_join = std::move(thread);
    }
    asio::post(io, [this, goodbye] {
      asio::error_code ec;
      announce_timer.cancel();
      if (goodbye.enabled && goodbye.port > 0 && mdns_socket.is_open()) {
        SendMulticastAnnouncement(goodbye, 0, false);
      }
      if (mdns_socket.is_open()) mdns_socket.close(ec);
      if (probe_socket.is_open()) probe_socket.close(ec);
    });
    if (to_join.joinable()) to_join.join();
    {
      // 若工作线程已提前退出，确保 socket/timer 同步兜底关闭。
      asio::error_code ec;
      announce_timer.cancel();
      if (mdns_socket.is_open()) mdns_socket.close(ec);
      if (probe_socket.is_open()) probe_socket.close(ec);
    }
    rate_limit.clear();
    last_mdns_reply = {};
    joined_v4_ifaces.clear();
  }
};

LanDiscoveryResponder::LanDiscoveryResponder()
    : impl_(std::make_unique<Impl>()) {}

LanDiscoveryResponder::~LanDiscoveryResponder() { Stop(); }

void LanDiscoveryResponder::Update(const DiscoveryInfo& next) {
  DiscoveryInfo normalized = next;
  if (normalized.host_name.empty()) normalized.host_name = DetectHostName();
  if (normalized.platform.empty()) normalized.platform = CurrentPlatformString();
  if (normalized.fingerprint_prefix.size() > 16)
    normalized.fingerprint_prefix.resize(16);
  normalized.fingerprint_prefix = ToLowerAscii(normalized.fingerprint_prefix);
  if (normalized.device_id_hash.size() > 16)
    normalized.device_id_hash.resize(16);
  normalized.device_id_hash = ToLowerAscii(normalized.device_id_hash);

  if (!normalized.enabled || normalized.port == 0) {
    Stop();
    return;
  }

  bool changed = false;
  bool just_started = false;
  {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    if (!SameSignature(impl_->info, normalized)) {
      changed = true;
      impl_->info = normalized;
    }
    if (!impl_->started) {
      impl_->EnsureStartedLocked();
      just_started = impl_->started;
    }
  }
  if (!just_started && !changed) return;
  asio::post(impl_->io, [raw = impl_.get(), just_started] {
    if (raw->stopping) return;
    if (!just_started) {
      std::lock_guard<std::mutex> lock(raw->mutex);
      raw->JoinInterfacesLocked();
    }
    raw->ScheduleAnnounce(2);
  });
}

void LanDiscoveryResponder::Stop() {
  if (impl_) impl_->StopInternal();
}

}  // namespace crossdesk::lan

#else

namespace crossdesk::lan {
struct LanDiscoveryResponder::Impl {};
LanDiscoveryResponder::LanDiscoveryResponder() = default;
LanDiscoveryResponder::~LanDiscoveryResponder() = default;
void LanDiscoveryResponder::Update(const DiscoveryInfo&) {}
void LanDiscoveryResponder::Stop() {}
}  // namespace crossdesk::lan

#endif
