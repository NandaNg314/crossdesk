#import "CrossDeskKeymapVault.h"

#include <atomic>
#include <string>

#include "../../../../libs/keymap_sync/include/keymap_sync/floating_keymap.h"
#include "../../../../libs/keymap_sync/include/keymap_sync/keymap_vault.h"

namespace {

// UserDefaults 键名（与安卓语义一致，iOS 使用独立命名空间）。
NSString *const kFloatingKeymapDefaultsKey = @"crossdesk.floating_keymap_v1";
std::atomic<int64_t> g_last_vault_updated_at{0};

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
  if (!json || json.length == 0 || json.length > 262144) return NO;
  bool ok = false;
  auto parsed = crossdesk::keymap_sync::ParseFloatingKeymap(json.UTF8String, &ok);
  if (!ok) return NO;
  std::string normalized = crossdesk::keymap_sync::SerializeFloatingKeymap(parsed);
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

- (NSString *)buildGetRequestJSON {
  static std::atomic<uint32_t> counter{1};
  std::string req = crossdesk::keymap_sync::KeymapVaultClient::BuildGetRequest(counter.fetch_add(1));
  if (req.empty()) return nil;
  return [NSString stringWithUTF8String:req.c_str()];
}

- (NSString *)buildPutRequestJSONWithKeyboardProfile:(NSString *)keyboardProfile
                                         isMacRemote:(BOOL)isMacRemote {
  using namespace crossdesk::keymap_sync;
  NSString *rawFloating = [CrossDeskKeymapVault localFloatingKeymapJSON];
  std::string floatingStr = rawFloating.UTF8String ?: "";
  bool ok = false;
  auto parsed = ParseFloatingKeymap(floatingStr, &ok);
  if (!ok) return nil;
  std::string normalized = SerializeFloatingKeymap(parsed);

  VaultData data;
  data.floatingKeymapJson = normalized;
  data.sourcePlatform = "ios";
  if (keyboardProfile && keyboardProfile.length > 0) {
    std::string prof = keyboardProfile.UTF8String ?: "";
    if (isMacRemote) data.keyboardMacos = prof;
    else data.keyboardWindows = prof;
  }

  const int64_t now_ms = static_cast<int64_t>([[NSDate date] timeIntervalSince1970] * 1000.0);
  // 使用本地时间戳参与被控端 updated_at 新旧仲裁。
  int64_t last = g_last_vault_updated_at.load();
  int64_t effective_ts = now_ms > last ? now_ms : (last + 1);
  g_last_vault_updated_at.store(effective_ts);
  std::string put = KeymapVaultClient::BuildPutRequest(1, effective_ts, data);
  if (put.empty()) return nil;
  return [NSString stringWithUTF8String:put.c_str()];
}

+ (NSDictionary *)parseIncomingReplyJSON:(NSString *)json {
  if (!json || json.length == 0 || json.length > 65536) return nil;
  using namespace crossdesk::keymap_sync;
  std::string bytes = json.UTF8String ?: "";
  if (!KeymapVaultClient::MayHandle(bytes)) return nil;
  auto event = KeymapVaultClient::ParseIncoming(bytes);
  if (!event.valid || event.op != "reply") return nil;

  int64_t prev = g_last_vault_updated_at.load();
  while (event.updatedAt > prev) {
    if (g_last_vault_updated_at.compare_exchange_weak(prev, event.updatedAt)) break;
  }

  if (!event.ok) {
    return @{
      @"ok": @NO,
      @"stale": @NO,
      @"floatingJSON": @"",
      @"keyboardProfile": @"",
      @"updatedAt": @(event.updatedAt),
      @"error": [NSString stringWithUTF8String:event.error.c_str()] ?: @"unknown"
    };
  }

  NSString *mergedFloating = @"";
  if (!event.data.floatingKeymapJson.empty()) {
    bool ok = false;
    auto parsed = ParseFloatingKeymap(event.data.floatingKeymapJson, &ok);
    if (ok) {
      mergedFloating = [NSString stringWithUTF8String:SerializeFloatingKeymap(parsed).c_str()];
    }
  }

  NSString *kbProfile = @"";
  if (!event.data.keyboardWindows.empty()) {
    kbProfile = [NSString stringWithUTF8String:event.data.keyboardWindows.c_str()];
  } else if (!event.data.keyboardMacos.empty()) {
    kbProfile = [NSString stringWithUTF8String:event.data.keyboardMacos.c_str()];
  }

  return @{
    @"ok": @YES,
    @"stale": @(event.stale),
    @"floatingJSON": mergedFloating,
    @"keyboardProfile": kbProfile,
    @"updatedAt": @(event.updatedAt),
    @"error": @""
  };
}

@end
