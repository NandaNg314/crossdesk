/*
 * @Author: DI JUNKUN
 * @Date: 2026-12-17
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#ifndef _MOBILE_KEYBOARD_MAPPING_H_
#define _MOBILE_KEYBOARD_MAPPING_H_

#include <keyboard_mapper.h>
#include "mobile_game_input.h"

#include <chrono>
#include <map>

namespace crossdesk::mobile_controller {

// Stateless editor for all three native UIs. Only "profile" is persisted.
std::string UpdateKeyboardMapping(const std::string& request, bool local_mac = false,
                                  int (*native_key)(int) = nullptr);

class MobileKeyboardMapping {
 public:
  std::vector<KeyboardMapper::Edge> Apply(int key, bool down, const std::string& encoded,
                                          bool swap) {
    if (mapper_.Empty() && encoded != encoded_) {
      std::string clean = encoded;
      clean.erase(std::remove(clean.begin(), clean.end(), '\r'), clean.end());
      KeyboardProfile next;
      if (next.Decode(clean)) {
        profile_ = std::move(next);
        encoded_ = std::move(clean);
      }
    }
    // Android and iOS deliver generic modifier VKs. With a custom profile
    // use the same left-side VKs that a synthesized shortcut would hold.
    if (!encoded_.empty() && key >= 16 && key <= 18) key = 0xA0 + 2 * (key - 16);
    KeyboardStateKey input{size_t(key), 0, false};
    // Without a profile the platform has already applied its legacy shortcuts.
    auto edges = mapper_.Apply(input, down, profile_, !encoded_.empty() && swap);
    edges.erase(std::remove_if(edges.begin(), edges.end(), [&](const auto& edge) {
      return raw_owners_.count(edge.key.key_value) != 0;
    }), edges.end());
    return edges;
  }

  // One balanced down/up pair per widget. True means send the raw edge.
  bool ApplyRaw(size_t vk, bool down) {
    if (down) {
      if (++raw_owners_[vk] != 1) return false;
    } else {
      auto it = raw_owners_.find(vk);
      if (it == raw_owners_.end() || --it->second != 0) return false;
      raw_owners_.erase(it);
    }
    return std::none_of(Held().begin(), Held().end(),
                        [vk](const auto& key) { return key.key_value == vk; });
  }

  const KeyboardMapper::Keys& Held() const { return mapper_.Held(); }
  void Reset() { *this = {}; }

  // Called on the serialized RTC maintenance timer (10 ms to 1 s). A single
  // final empty snapshot reconciles releases without idle network traffic.
  std::string Heartbeat(const GameInput& game) {
    const auto now = std::chrono::steady_clock::now();
    if (now - last_heartbeat_ < std::chrono::milliseconds(250)) return {};
    RemoteAction action{};
    action.type = keyboard_state;
    auto& state = action.ks;
    state = {};
    auto add = [&](size_t vk) {
      if (state.pressed_count >= kMaxKeyboardStateKeys) return;
      for (size_t i = 0; i < state.pressed_count; ++i)
        if (state.pressed_keys[i].key_value == vk) return;
      state.pressed_keys[state.pressed_count++] = {vk, 0, false};
    };
    for (const auto& entry : raw_owners_) add(entry.first);
    for (const auto& key : Held()) add(key.key_value);
    for (const auto& [slot, key] : game.HeldBindings())
      if (key > 0) add(key);
    if (!state.pressed_count && !was_held_) return {};
    was_held_ = state.pressed_count != 0;
    last_heartbeat_ = now;
    state.seq = ++sequence_;
    return action.to_json();
  }

 private:
  uint32_t sequence_ = 0;
  bool was_held_ = false;
  std::chrono::steady_clock::time_point last_heartbeat_{};
  KeyboardMapper mapper_;
  std::map<size_t, size_t> raw_owners_;
  KeyboardProfile profile_;
  std::string encoded_;
};

}  // namespace crossdesk::mobile_controller

#endif
