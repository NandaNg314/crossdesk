#import "CrossDeskKeymapVault.h"

#include <atomic>
#include <string>

#include "../../../../libs/keymap_sync/include/keymap_sync/floating_keymap.h"
#include "../../../../libs/keymap_sync/include/keymap_sync/keymap_vault.h"

namespace {

// UserDefaults 键名（与安卓语义一致，iOS 使用独立命名空间）。
NSString *const kFloatingKeymapDefaultsKey = @"crossdesk.floating_keymap_v1";
// GET 与 PUT 共用同一进程级递增请求号（从 100 起，避开旧版硬编码 1/2），确保回包 requestId 可严格关联。
std::atomic<uint32_t> g_vault_request_id{100};

}  // namespace

@implementation CrossDeskKeymapVault

+ (NSString *)localFloatingKeymapJSON {
  NSString *saved = [[NSUserDefaults standardUserDefaults] stringForKey:kFloatingKeymapDefaultsKey];
  if (saved.length > 0) {
    bool ok = false;
    auto parsed = crossdesk::keymap_sync::ParseFloatingKeymap(saved.UTF8String, &ok);
    if (ok) {
      return [NSString stringWithUTF8String:crossdesk::keymap_sync::SerializeFloatingKeymap(parsed).c_str()];
    }
  }
  // 首次使用默认给出安卓同款的默认效率方案（默认不自动开启，等用户开启或从电脑同步）。
  crossdesk::keymap_sync::FloatingKeymap km;
  km.enabled = false;
  km.profiles.push_back(crossdesk::keymap_sync::BuildDefaultFloatingProfile());
  km.activeProfileId = km.profiles.front().id;
  return [NSString stringWithUTF8String:crossdesk::keymap_sync::SerializeFloatingKeymap(km).c_str()];
}

+ (BOOL)setLocalFloatingKeymapJSON:(NSString *)json {
  bool ok = false;
  auto parsed = crossdesk::keymap_sync::ParseFloatingKeymap(json.UTF8String, &ok);
  if (!ok) return NO;
  std::string normalized = crossdesk::keymap_sync::SerializeFloatingKeymap(parsed);
  if (normalized.empty() || normalized.size() > 256U * 1024U) return NO;
  [[NSUserDefaults standardUserDefaults] setObject:[NSString stringWithUTF8String:normalized.c_str()]
                                            forKey:kFloatingKeymapDefaultsKey];
  return YES;
}

+ (BOOL)selectFloatingProfile:(NSString *)profileId {
  if (!profileId.length) return NO;
  NSString *raw = [self localFloatingKeymapJSON];
  auto parsed = crossdesk::keymap_sync::ParseFloatingKeymap(raw.UTF8String, nullptr);
  bool found = false;
  for (const auto &p : parsed.profiles) {
    if (p.id == profileId.UTF8String) {
      found = true;
      break;
    }
  }
  if (!found) return NO;
  parsed.activeProfileId = profileId.UTF8String;
  return [self setLocalFloatingKeymapJSON:[NSString stringWithUTF8String:crossdesk::keymap_sync::SerializeFloatingKeymap(parsed).c_str()]];
}

- (NSString *)buildGetRequestJSONWithRequestId:(uint32_t *)requestId {
  const uint32_t nextId = g_vault_request_id.fetch_add(1) + 1;
  std::string req = crossdesk::keymap_sync::KeymapVaultClient::BuildGetRequest(nextId);
  if (req.empty()) return nil;
  if (requestId) *requestId = nextId;
  return [NSString stringWithUTF8String:req.c_str()];
}

- (NSString *)buildPutRequestJSONWithKeyboardWindows:(NSString *)keyboardWindows
                                       keyboardMacos:(NSString *)keyboardMacos
                                          requestId:(uint32_t *)requestId {
  using namespace crossdesk::keymap_sync;
  VaultData data;
  data.floatingKeymapJson = [CrossDeskKeymapVault localFloatingKeymapJSON].UTF8String;
  data.sourcePlatform = "ios";
  if (keyboardWindows) {
    data.hasKeyboardWindows = true;
    data.keyboardWindows.assign(keyboardWindows.UTF8String, [keyboardWindows lengthOfBytesUsingEncoding:NSUTF8StringEncoding]);
  }
  if (keyboardMacos) {
    data.hasKeyboardMacos = true;
    data.keyboardMacos.assign(keyboardMacos.UTF8String, [keyboardMacos lengthOfBytesUsingEncoding:NSUTF8StringEncoding]);
  }

  const uint32_t nextId = g_vault_request_id.fetch_add(1) + 1;
  const int64_t now_ms = static_cast<int64_t>([[NSDate date] timeIntervalSince1970] * 1000.0);
  std::string put = KeymapVaultClient::BuildPutRequest(nextId, now_ms, data);
  if (put.empty()) return nil;
  if (requestId) *requestId = nextId;
  return [NSString stringWithUTF8String:put.c_str()];
}

+ (NSDictionary<NSString *, id> *)parseIncomingReplyJSON:(NSString *)json {
  if (!json || json.length == 0 || json.length > 65536) return nil;
  using namespace crossdesk::keymap_sync;
  const char *utf8 = json.UTF8String;
  if (!utf8) return nil;
  const std::string_view bytes(utf8, [json lengthOfBytesUsingEncoding:NSUTF8StringEncoding]);
  const auto event = KeymapVaultClient::ParseIncoming(bytes);
  if (!event.valid || event.op != "reply") return nil;

  // ParseIncoming already validates and canonicalizes each present field.
  return @{
    @"requestId": @(event.requestId),
    @"ok": @(event.ok),
    @"floatingJSON": [NSString stringWithUTF8String:event.data.floatingKeymapJson.c_str()] ?: @"",
    @"hasKeyboardWindows": @(event.data.hasKeyboardWindows),
    @"keyboardWindows": [NSString stringWithUTF8String:event.data.keyboardWindows.c_str()] ?: @"",
    @"hasKeyboardMacos": @(event.data.hasKeyboardMacos),
    @"keyboardMacos": [NSString stringWithUTF8String:event.data.keyboardMacos.c_str()] ?: @"",
    @"updatedAt": @(event.updatedAt),
    @"error": [NSString stringWithUTF8String:event.error.c_str()] ?: @""
  };
}

@end
