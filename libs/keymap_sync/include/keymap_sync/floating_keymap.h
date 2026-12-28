#pragma once

#include <cstddef>
#include <string>
#include <string_view>
#include <vector>

namespace crossdesk::keymap_sync {

inline constexpr int kMinSizeDp = 36;
inline constexpr int kMaxSizeDp = 88;
inline constexpr int kDefaultSizeDp = 48;
inline constexpr double kMinOpacity = 0.20;
inline constexpr double kMaxOpacity = 1.00;
inline constexpr double kDefaultOpacity = 0.78;
inline constexpr double kMinScale = 0.75;
inline constexpr double kMaxScale = 1.50;
inline constexpr double kMinNormX = 0.04;
inline constexpr double kMaxNormX = 0.96;
inline constexpr double kMinNormY = 0.06;
inline constexpr double kMaxNormY = 0.94;
inline constexpr std::size_t kMaxProfiles = 16;
inline constexpr std::size_t kMaxWidgetsPerProfile = 48;

struct Widget {
  std::string id;
  std::string type = "SINGLE_KEY";
  std::string label;
  int key = 0;
  std::vector<int> modifiers;
  double normX = 0.5;
  double normY = 0.5;
  int sizeDp = kDefaultSizeDp;
  double opacity = kDefaultOpacity;
};

struct Profile {
  std::string id;
  std::string name;
  std::vector<Widget> widgets;
};

struct FloatingKeymap {
  bool enabled = false;
  double globalOpacity = kDefaultOpacity;
  double globalScale = 1.0;
  std::string activeProfileId;
  std::vector<Profile> profiles;
};

int NormalizeVk(int code);
std::vector<int> NormalizeModifiers(const std::vector<int>& raw);

FloatingKeymap ParseFloatingKeymap(std::string_view json_text, bool* ok = nullptr);
std::string SerializeFloatingKeymap(const FloatingKeymap& keymap);
Profile BuildDefaultFloatingProfile();
std::string DisplayLabel(const Widget& widget);

}  // namespace crossdesk::keymap_sync
