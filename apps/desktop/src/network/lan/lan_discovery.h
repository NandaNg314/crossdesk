/*
 * CrossDesk 局域网免外网自动发现服务（mDNS _crossdesk._tcp.local. + UDP 52889 探测响应兜底）
 * 注意：libs/controller/mobile_direct.lua 会通配编译 apps/desktop/src/network/lan/ 下全部 cpp 进移动端，
 * 因此 Android / iOS 端仅保留轻量空壳 stub，不依赖任何桌面端 socket 或系统库。
 */

#ifndef _LAN_DISCOVERY_H_
#define _LAN_DISCOVERY_H_

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "lan_identity.h"

namespace crossdesk::lan {

struct DiscoveryInfo {
  bool enabled = false;
  uint16_t port = 52888;
  std::string host_name;
  std::string platform;
  std::string fingerprint_prefix;  // 证书指纹前 16 位小写 hex
  std::string device_id_hash;      // sha256(9位设备ID) 前 16 位小写 hex（绝不广播明文 ID）
  std::vector<Interface> interfaces;
};

class LanDiscoveryResponder {
 public:
  LanDiscoveryResponder();
  ~LanDiscoveryResponder();
  LanDiscoveryResponder(const LanDiscoveryResponder&) = delete;
  LanDiscoveryResponder& operator=(const LanDiscoveryResponder&) = delete;

  void Update(const DiscoveryInfo& info);
  void Stop();

 private:
  struct Impl;
  std::unique_ptr<Impl> impl_;
};

}  // namespace crossdesk::lan

#endif
