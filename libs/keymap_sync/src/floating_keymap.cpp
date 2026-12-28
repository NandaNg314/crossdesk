#include "keymap_sync/floating_keymap.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <exception>
#include <iomanip>
#include <limits>
#include <sstream>
#include <string>
#include <unordered_set>
#include <utility>

#include "nlohmann/json.hpp"

namespace crossdesk::keymap_sync {
namespace {

using json = nlohmann::json;

// 无异常构建不能出现 try/catch 语法，JSON 的无效输入仍由 discarded 状态处理。
#if (defined(_HAS_EXCEPTIONS) && _HAS_EXCEPTIONS == 0) || \
    (!defined(_HAS_EXCEPTIONS) && !defined(__cpp_exceptions) && !defined(__EXCEPTIONS) && \
     !defined(_CPPUNWIND))
#define KEYMAP_SYNC_TRY if (true)
#define KEYMAP_SYNC_CATCH(exception_type) else if (false)
#else
#define KEYMAP_SYNC_TRY try
#define KEYMAP_SYNC_CATCH(exception_type) catch (exception_type)
#endif

constexpr std::size_t kMaxFloatingJsonBytes = 256U * 1024U;
constexpr int kVkMax = 0xff;

bool IsAsciiTrimByte(unsigned char value) {
  return value <= 0x20U;
}

std::string TrimAsciiControls(std::string value) {
  std::size_t first = 0;
  while (first < value.size() && IsAsciiTrimByte(static_cast<unsigned char>(value[first]))) {
    ++first;
  }
  std::size_t last = value.size();
  while (last > first && IsAsciiTrimByte(static_cast<unsigned char>(value[last - 1]))) {
    --last;
  }
  return value.substr(first, last - first);
}

bool IsContinuation(unsigned char value) {
  return (value & 0xc0U) == 0x80U;
}

std::size_t ValidUtf8SequenceLength(const std::string& value, std::size_t offset) {
  const unsigned char first = static_cast<unsigned char>(value[offset]);
  if (first <= 0x7fU) return 1;
  if (first >= 0xc2U && first <= 0xdfU) {
    if (offset + 1 < value.size() && IsContinuation(static_cast<unsigned char>(value[offset + 1]))) {
      return 2;
    }
    return 1;
  }
  if (first >= 0xe0U && first <= 0xefU) {
    if (offset + 2 >= value.size()) return 1;
    const unsigned char second = static_cast<unsigned char>(value[offset + 1]);
    const unsigned char third = static_cast<unsigned char>(value[offset + 2]);
    const bool second_ok = first == 0xe0U ? second >= 0xa0U && second <= 0xbfU
                                         : first == 0xedu ? second >= 0x80U && second <= 0x9fU
                                                          : second >= 0x80U && second <= 0xbfU;
    return second_ok && IsContinuation(third) ? 3 : 1;
  }
  if (first >= 0xf0U && first <= 0xf4U) {
    if (offset + 3 >= value.size()) return 1;
    const unsigned char second = static_cast<unsigned char>(value[offset + 1]);
    const unsigned char third = static_cast<unsigned char>(value[offset + 2]);
    const unsigned char fourth = static_cast<unsigned char>(value[offset + 3]);
    const bool second_ok = first == 0xf0U ? second >= 0x90U && second <= 0xbfU
                                         : first == 0xf4U ? second >= 0x80U && second <= 0x8fU
                                                          : second >= 0x80U && second <= 0xbfU;
    return second_ok && IsContinuation(third) && IsContinuation(fourth) ? 4 : 1;
  }
  return 1;
}

std::string TruncateUtf8(std::string value, std::size_t max_codepoints) {
  std::size_t offset = 0;
  std::size_t codepoints = 0;
  while (offset < value.size() && codepoints < max_codepoints) {
    offset += ValidUtf8SequenceLength(value, offset);
    ++codepoints;
  }
  if (offset < value.size()) value.resize(offset);
  return value;
}

std::string CleanText(const std::string& value, std::size_t max_codepoints) {
  return TruncateUtf8(TrimAsciiControls(value), max_codepoints);
}

bool IsWidgetType(const std::string& type) {
  static constexpr std::array<std::string_view, 9> kTypes = {
      "SINGLE_KEY",       "COMBO_KEY",       "MOUSE_LEFT",
      "MOUSE_RIGHT",      "MOUSE_MIDDLE",    "SCROLL_WHEEL",
      "ACTION_CLIPBOARD", "ACTION_DRAWER",   "ACTION_KEYBOARD",
  };
  return std::find(kTypes.begin(), kTypes.end(), type) != kTypes.end();
}

std::string ReadString(const json& object, const char* key) {
  const auto it = object.find(key);
  if (it == object.end() || !it->is_string()) return {};
  return it->get<std::string>();
}

bool ReadFiniteNumber(const json& object, const char* key, double* value) {
  const auto it = object.find(key);
  if (it == object.end() || !it->is_number()) return false;
  KEYMAP_SYNC_TRY {
    const double parsed = it->get<double>();
    if (!std::isfinite(parsed)) return false;
    *value = parsed;
    return true;
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return false;
  }
}

double ReadClampedNumber(const json& object, const char* key, double fallback, double minimum,
                         double maximum) {
  double value = fallback;
  if (ReadFiniteNumber(object, key, &value)) {
    value = std::clamp(value, minimum, maximum);
  }
  return value;
}

int ReadKeyCode(const json& object, const char* key, int fallback) {
  double value = 0;
  if (!ReadFiniteNumber(object, key, &value) || value < std::numeric_limits<int>::min() ||
      value > std::numeric_limits<int>::max()) {
    return fallback;
  }
  return static_cast<int>(value);
}

int ReadSizeDp(const json& object) {
  double value = kDefaultSizeDp;
  if (!ReadFiniteNumber(object, "sizeDp", &value)) return kDefaultSizeDp;
  if (value <= kMinSizeDp) return kMinSizeDp;
  if (value >= kMaxSizeDp) return kMaxSizeDp;
  return static_cast<int>(value);
}

std::string NextDeterministicId(const char* prefix, std::size_t* counter,
                                const std::unordered_set<std::string>& used) {
  std::string candidate;
  do {
    candidate = std::string(prefix) + std::to_string(*counter);
    ++(*counter);
  } while (used.find(candidate) != used.end());
  return candidate;
}

Widget ParseWidget(const json& object, double fallback_opacity, std::size_t* widget_counter,
                   std::unordered_set<std::string>* widget_ids,
                   std::unordered_set<std::string>* profile_widget_ids) {
  Widget widget;
  widget.id = ReadString(object, "id");
  if (widget.id.empty()) {
    widget.id = NextDeterministicId("w-", widget_counter, *widget_ids);
  } else if (profile_widget_ids->find(widget.id) != profile_widget_ids->end()) {
    const std::string original_id = widget.id;
    std::size_t suffix = 2;
    do {
      widget.id = original_id + "-" + std::to_string(suffix);
      ++suffix;
    } while (profile_widget_ids->find(widget.id) != profile_widget_ids->end());
  }
  widget_ids->insert(widget.id);
  profile_widget_ids->insert(widget.id);

  const std::string type = ReadString(object, "type");
  widget.type = IsWidgetType(type) ? type : "SINGLE_KEY";
  widget.label = CleanText(ReadString(object, "label"), 24);
  widget.key = NormalizeVk(ReadKeyCode(object, "key", 0));

  std::vector<int> raw_modifiers;
  const auto modifiers = object.find("modifiers");
  if (modifiers != object.end() && modifiers->is_array()) {
    const std::size_t count = std::min<std::size_t>(4, modifiers->size());
    raw_modifiers.reserve(count);
    for (std::size_t i = 0; i < count; ++i) {
      const json& item = (*modifiers)[i];
      if (!item.is_number()) {
        raw_modifiers.push_back(0);
        continue;
      }
      KEYMAP_SYNC_TRY {
        const double value = item.get<double>();
        raw_modifiers.push_back(std::isfinite(value) &&
                                        value >= std::numeric_limits<int>::min() &&
                                        value <= std::numeric_limits<int>::max()
                                    ? static_cast<int>(value)
                                    : 0);
      } KEYMAP_SYNC_CATCH(const std::exception&) {
        raw_modifiers.push_back(0);
      }
    }
  }
  widget.modifiers = NormalizeModifiers(raw_modifiers);
  widget.normX = ReadClampedNumber(object, "normX", 0.5, kMinNormX, kMaxNormX);
  widget.normY = ReadClampedNumber(object, "normY", 0.5, kMinNormY, kMaxNormY);
  widget.sizeDp = ReadSizeDp(object);
  widget.opacity = ReadClampedNumber(object, "opacity", fallback_opacity, kMinOpacity, kMaxOpacity);
  return widget;
}

Profile ParseProfile(const json& object, double fallback_opacity, std::size_t* profile_counter,
                     std::size_t* widget_counter, std::unordered_set<std::string>* profile_ids,
                     std::unordered_set<std::string>* widget_ids) {
  Profile profile;
  profile.id = ReadString(object, "id");
  if (profile.id.empty()) {
    profile.id = NextDeterministicId("p-", profile_counter, *profile_ids);
  }
  profile_ids->insert(profile.id);
  profile.name = CleanText(ReadString(object, "name"), 32);
  if (profile.name.empty()) profile.name = "默认效率方案";

  const auto widgets = object.find("widgets");
  std::unordered_set<std::string> profile_widget_ids;
  if (widgets != object.end() && widgets->is_array()) {
    for (const json& item : *widgets) {
      if (profile.widgets.size() >= kMaxWidgetsPerProfile) break;
      if (!item.is_object()) continue;
      profile.widgets.push_back(
          ParseWidget(item, fallback_opacity, widget_counter, widget_ids, &profile_widget_ids));
    }
  }
  return profile;
}

double SafeOpacity(double value, double fallback) {
  return std::isfinite(value) ? std::clamp(value, kMinOpacity, kMaxOpacity)
                              : std::clamp(fallback, kMinOpacity, kMaxOpacity);
}

double SafeNorm(double value, double fallback, double minimum, double maximum) {
  return std::isfinite(value) ? std::clamp(value, minimum, maximum)
                              : std::clamp(fallback, minimum, maximum);
}

std::string KeyLabel(int code) {
  const int normalized = NormalizeVk(code);
  if (normalized == 0) return {};
  if (normalized >= 'A' && normalized <= 'Z') {
    return std::string(1, static_cast<char>(normalized));
  }
  if (normalized >= '0' && normalized <= '9') {
    return std::string(1, static_cast<char>(normalized));
  }
  if (normalized >= 0x70 && normalized <= 0x7b) {
    return "F" + std::to_string(normalized - 0x70 + 1);
  }
  switch (normalized) {
    case 0x08:
      return "Bksp";
    case 0x09:
      return "Tab";
    case 0x0d:
      return "Enter";
    case 0x13:
      return "Pause";
    case 0x14:
      return "Caps";
    case 0x1b:
      return "Esc";
    case 0x20:
      return "Space";
    case 0x21:
      return "PgUp";
    case 0x22:
      return "PgDn";
    case 0x23:
      return "End";
    case 0x24:
      return "Home";
    case 0x25:
      return "←";
    case 0x26:
      return "↑";
    case 0x27:
      return "→";
    case 0x28:
      return "↓";
    case 0x2c:
      return "PrtScr";
    case 0x2d:
      return "Ins";
    case 0x2e:
      return "Del";
    case 0x5b:
      return "Win";
    case 0x5c:
      return "Win";
    case 0x90:
      return "NumLk";
    case 0x91:
      return "ScrLk";
    case 0xa0:
    case 0xa1:
      return "Shift";
    case 0xa2:
    case 0xa3:
      return "Ctrl";
    case 0xa4:
    case 0xa5:
      return "Alt";
    case 0xba:
      return ";";
    case 0xbb:
      return "=";
    case 0xbc:
      return ",";
    case 0xbd:
      return "-";
    case 0xbe:
      return ".";
    case 0xbf:
      return "/";
    case 0xc0:
      return "`";
    case 0xdb:
      return "[";
    case 0xdc:
      return "\\";
    case 0xdd:
      return "]";
    case 0xde:
      return "'";
    case 0x60:
    case 0x61:
    case 0x62:
    case 0x63:
    case 0x64:
    case 0x65:
    case 0x66:
    case 0x67:
    case 0x68:
    case 0x69:
      return "N" + std::to_string(normalized - 0x60);
    case 0x6a:
      return "N*";
    case 0x6b:
      return "N+";
    case 0x6d:
      return "N-";
    case 0x6e:
      return "N.";
    case 0x6f:
      return "N/";
    default:
      break;
  }
  std::ostringstream stream;
  stream << "0x" << std::uppercase << std::hex << normalized;
  return stream.str();
}

std::string ModifierLabel(int code) {
  switch (NormalizeVk(code)) {
    case 0xa0:
    case 0xa1:
      return "Shift";
    case 0xa2:
    case 0xa3:
      return "Ctrl";
    case 0xa4:
    case 0xa5:
      return "Alt";
    case 0x5b:
    case 0x5c:
      return "Win";
    default:
      return {};
  }
}

}  // namespace

int NormalizeVk(int code) {
  // VK 由一个字节承载，先拒绝越界值可以避免无效码在跨平台传输中扩散。
  if (code < 0 || code > kVkMax) return 0;
  switch (code) {
    case 0x10:
      return 0xa0;
    case 0x11:
      return 0xa2;
    case 0x12:
      return 0xa4;
    case 0x5b:
      return 0x5b;
    default:
      return code;
  }
}

std::vector<int> NormalizeModifiers(const std::vector<int>& raw) {
  bool ctrl = false;
  bool shift = false;
  bool alt = false;
  bool win = false;
  for (const int value : raw) {
    const int normalized = NormalizeVk(value);
    if (normalized == 0xa2 || normalized == 0xa3) {
      ctrl = true;
    } else if (normalized == 0xa0 || normalized == 0xa1) {
      shift = true;
    } else if (normalized == 0xa4 || normalized == 0xa5) {
      alt = true;
    } else if (normalized == 0x5b || normalized == 0x5c) {
      win = true;
    }
  }
  std::vector<int> result;
  result.reserve(4);
  if (ctrl) result.push_back(0xa2);
  if (shift) result.push_back(0xa0);
  if (alt) result.push_back(0xa4);
  if (win) result.push_back(0x5b);
  return result;
}

FloatingKeymap ParseFloatingKeymap(std::string_view json_text, bool* ok) {
  if (ok != nullptr) *ok = false;
  FloatingKeymap result;
  if (json_text.size() > kMaxFloatingJsonBytes) return result;

  KEYMAP_SYNC_TRY {
    const json root = json::parse(json_text, nullptr, false);
    if (root.is_discarded() || !root.is_object()) return result;
    const auto enabled = root.find("enabled");
    result.enabled = enabled != root.end() && enabled->is_boolean() && enabled->get<bool>();
    result.globalOpacity = ReadClampedNumber(root, "globalOpacity", kDefaultOpacity,
                                             kMinOpacity, kMaxOpacity);
    result.globalScale = ReadClampedNumber(root, "globalScale", 1.0, kMinScale, kMaxScale);
    result.activeProfileId = ReadString(root, "activeProfileId");

    std::size_t profile_counter = 0;
    std::size_t widget_counter = 0;
    std::unordered_set<std::string> profile_ids;
    std::unordered_set<std::string> widget_ids;
    const auto profiles = root.find("profiles");
    if (profiles != root.end() && profiles->is_array()) {
      for (const json& item : *profiles) {
        if (result.profiles.size() >= kMaxProfiles) break;
        if (!item.is_object()) continue;
        result.profiles.push_back(ParseProfile(item, result.globalOpacity, &profile_counter,
                                               &widget_counter, &profile_ids, &widget_ids));
      }
    }
    if (result.profiles.empty()) result.profiles.push_back(BuildDefaultFloatingProfile());
    const bool active_found = std::any_of(
        result.profiles.begin(), result.profiles.end(), [&](const Profile& profile) {
          return profile.id == result.activeProfileId;
        });
    if (!active_found) result.activeProfileId = result.profiles.front().id;
    if (ok != nullptr) *ok = true;
    return result;
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return FloatingKeymap{};
  }
}

std::string SerializeFloatingKeymap(const FloatingKeymap& keymap) {
  KEYMAP_SYNC_TRY {
    json root = json::object();
    const double global_opacity = SafeOpacity(keymap.globalOpacity, kDefaultOpacity);
    const double global_scale = std::isfinite(keymap.globalScale)
                                    ? std::clamp(keymap.globalScale, kMinScale, kMaxScale)
                                    : 1.0;
    root["enabled"] = keymap.enabled;
    root["globalOpacity"] = global_opacity;
    root["globalScale"] = global_scale;
    root["activeProfileId"] = keymap.activeProfileId;
    root["profiles"] = json::array();
    for (const Profile& profile : keymap.profiles) {
      json profile_json = json::object();
      profile_json["id"] = profile.id;
      profile_json["name"] = profile.name;
      profile_json["widgets"] = json::array();
      for (const Widget& widget : profile.widgets) {
        json widget_json = json::object();
        widget_json["id"] = widget.id;
        widget_json["type"] = IsWidgetType(widget.type) ? widget.type : "SINGLE_KEY";
        widget_json["label"] = widget.label;
        widget_json["key"] = NormalizeVk(widget.key);
        widget_json["modifiers"] = json::array();
        for (const int modifier : NormalizeModifiers(widget.modifiers)) {
          widget_json["modifiers"].push_back(modifier);
        }
        widget_json["normX"] = SafeNorm(widget.normX, 0.5, kMinNormX, kMaxNormX);
        widget_json["normY"] = SafeNorm(widget.normY, 0.5, kMinNormY, kMaxNormY);
        const int size = std::clamp(widget.sizeDp, kMinSizeDp, kMaxSizeDp);
        widget_json["sizeDp"] = size;
        widget_json["opacity"] = SafeOpacity(widget.opacity, global_opacity);
        profile_json["widgets"].push_back(std::move(widget_json));
      }
      root["profiles"].push_back(std::move(profile_json));
    }
    return root.dump(-1, ' ', false, json::error_handler_t::replace);
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return {};
  }
}

Profile BuildDefaultFloatingProfile() {
  Profile profile;
  profile.id = "default-efficiency";
  profile.name = "默认效率方案";

  profile.widgets.push_back(
      {"w-clipboard", "ACTION_CLIPBOARD", "粘贴板", 0, {}, 0.07, 0.22, 48, kDefaultOpacity});
  profile.widgets.push_back({"w-gitbash-paste", "COMBO_KEY", "GitBash粘贴", 0x2d,
                             NormalizeModifiers({0xa0}), 0.07, 0.38, 52, kDefaultOpacity});
  profile.widgets.push_back({"w-copy", "COMBO_KEY", "复制", 'C', NormalizeModifiers({0xa2}),
                             0.07, 0.54, 46, kDefaultOpacity});
  profile.widgets.push_back({"w-paste", "COMBO_KEY", "粘贴", 'V', NormalizeModifiers({0xa2}),
                             0.07, 0.70, 46, kDefaultOpacity});
  profile.widgets.push_back({"w-win-r", "COMBO_KEY", "Win+R", 'R', NormalizeModifiers({0x5b}),
                             0.92, 0.56, 48, kDefaultOpacity});
  profile.widgets.push_back({"w-prtscr", "SINGLE_KEY", "PrtScr", 0x2c, {}, 0.92, 0.72, 48,
                             kDefaultOpacity});
  profile.widgets.push_back(
      {"w-wheel", "SCROLL_WHEEL", "滚轮条", 0, {}, 0.83, 0.64, 46, kDefaultOpacity});
  return profile;
}

std::string DisplayLabel(const Widget& widget) {
  if (!widget.label.empty()) return widget.label;
  if (widget.type == "MOUSE_LEFT") return "左键";
  if (widget.type == "MOUSE_RIGHT") return "右键";
  if (widget.type == "MOUSE_MIDDLE") return "中键";
  if (widget.type == "SCROLL_WHEEL") return "滚轮";
  if (widget.type == "ACTION_CLIPBOARD") return "粘贴板";
  if (widget.type == "ACTION_DRAWER") return "操作";
  if (widget.type == "ACTION_KEYBOARD") return "键盘";
  if (widget.type == "COMBO_KEY") {
    std::string result;
    const int normalized_key = NormalizeVk(widget.key);
    const std::vector<int> modifiers = NormalizeModifiers(widget.modifiers);
    for (const int modifier : modifiers) {
      const std::string label = ModifierLabel(modifier);
      if (label.empty()) continue;
      if (!result.empty()) result += "+";
      result += label;
    }
    if (normalized_key != 0 &&
        std::find(modifiers.begin(), modifiers.end(), normalized_key) == modifiers.end()) {
      const std::string key_label = KeyLabel(normalized_key);
      if (!key_label.empty()) {
        if (!result.empty()) result += "+";
        result += key_label;
      }
    }
    return result;
  }
  return KeyLabel(widget.key);
}

}  // namespace crossdesk::keymap_sync
