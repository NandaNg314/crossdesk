#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>

namespace crossdesk::keymap_sync {

inline constexpr std::size_t kMaxFrameBytes = 60000;

bool IsValidKeyboardProfileString(const std::string& value);

struct VaultData {
  std::string keyboardWindows;
  std::string keyboardMacos;
  std::string floatingKeymapJson;
  std::string sourcePlatform;
  std::int64_t updatedAt = 0;

  // Nonempty strings are always present. Set the flag to send an explicit reset.
  bool hasKeyboardWindows = false;
  bool hasKeyboardMacos = false;

  bool empty() const;
};

class KeymapVaultStore {
 public:
  // 纯内存状态便于各平台注入自己的持久化层，也让协议处理可以直接测试。
  // v1 PUTs are ordered by host arrival. The client time is required on the
  // wire, but each accepted PUT receives a strictly increasing host timestamp.
  // HandleHostMessage 只接受 get 和 put。reply、delete、空 op 或非字符串 op
  // 会保持 handled=false，客户端消息可以先用 MayHandle 路由给 ParseIncoming。
  std::string HandleHostMessage(std::string_view bytes, std::int64_t now_ms,
                                bool* handled = nullptr, bool* changed = nullptr);
  const VaultData& data() const { return data_; }

  bool RestoreFromFileContent(std::string_view file_content);
  std::string ExportFileContent() const;

 private:
  VaultData data_;
};

class KeymapVaultClient {
 public:
  struct IncomingEvent {
    bool valid = false;
    std::string op;
    std::uint32_t requestId = 0;
    bool ok = false;
    bool stale = false;
    std::string error;
    std::int64_t updatedAt = 0;
    VaultData data;
  };

  static std::string BuildGetRequest(std::uint32_t requestId);
  static std::string BuildPutRequest(std::uint32_t requestId, std::int64_t updatedAtMs,
                                     const VaultData& data);
  // MayHandle 只确认帧是 version 1 的 keymap_vault envelope，因此 reply 也会返回 true。
  // 具体 op 和字段由 ParseIncoming 或 KeymapVaultStore 继续校验。
  static bool MayHandle(std::string_view bytes);
  static IncomingEvent ParseIncoming(std::string_view bytes);
};

}  // namespace crossdesk::keymap_sync
