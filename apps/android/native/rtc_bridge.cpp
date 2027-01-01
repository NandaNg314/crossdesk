#include <jni.h>
#include <filesystem>
#include <android/native_window_jni.h>
#include <android/data_space.h>
#include <dlfcn.h>
#include <libyuv.h>
#include <minirtc.h>
#include <remote_action.h>
#include <app_version.h>
#include <stream_names.h>
#include <system_audio_stream.h>
#include <web_clipboard_protocol.h>
#include <display_stream_id.h>
#include <nlohmann/json.hpp>
#include <array>
#include <atomic>
#include <algorithm>
#include <cstdint>
#include <cstring>
#include <limits>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <stdexcept>
#include <unordered_map>
#include <vector>
#include "controller_protocol.h"
#include "microphone_input.h"
#include <mobile_game_input.h>
#include <mobile_game_layout.h>
#include <mobile_keyboard_mapping.h>
#include <mobile_id_proxy.h>
#include <mobile_cursor_presentation.h>
#include <mobile_focus_tap.h>
#include "mobile_direct_connection.h"
#include "../../../libs/controller/include/mobile_device_trust.h"
#include "../../../libs/controller/include/mobile_wake.h"
#include "mobile_windows_unlock.h"
#include "file_transfer_session.h"
#include <mobile_file_browser.h>
#include "latest_frame_worker.h"
#include "video_picture.h"
#include "video_timing.h"

namespace {
using namespace crossdesk;
using nlohmann::json;
JavaVM* vm = nullptr;
struct Environment {
  JNIEnv* env = nullptr;
  bool attached = false;
  Environment() {
    if (!vm) return;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
      attached = vm->AttachCurrentThread(&env, nullptr) == JNI_OK;
      if (!attached) env = nullptr;
    }
  }
  ~Environment() { if (attached && vm) vm->DetachCurrentThread(); }
};
std::string String(JNIEnv* env, jstring value) {
  if (!env || !value) return {};
  const char* bytes = env->GetStringUTFChars(value, nullptr);
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return {};
  }
  if (!bytes) return {};
  std::string result(bytes);
  env->ReleaseStringUTFChars(value, bytes);
  if (env->ExceptionCheck()) env->ExceptionClear();
  return result;
}
// ART aborts the process on malformed Modified UTF-8 passed to NewStringUTF.
// Decode standard UTF-8 (including 4-byte supplementary characters) into
// UTF-16 ourselves and replace invalid or truncated sequences with U+FFFD.
jstring NewJavaStringFromUtf8(JNIEnv* env, const char* data, size_t len) {
  if (!env) return nullptr;
  std::vector<jchar> utf16;
  if (data && len > 0) {
    utf16.reserve(len);
    const auto* bytes = reinterpret_cast<const unsigned char*>(data);
    size_t i = 0;
    while (i < len) {
      const unsigned char b0 = bytes[i];
      uint32_t code_point = 0xFFFD;
      size_t advance = 1;
      if (b0 < 0x80) {
        code_point = b0;
      } else if (b0 >= 0xC2 && b0 <= 0xDF) {
        if (i + 1 < len && (bytes[i + 1] & 0xC0) == 0x80) {
          code_point = (uint32_t(b0 & 0x1F) << 6) | uint32_t(bytes[i + 1] & 0x3F);
          advance = 2;
        }
      } else if (b0 >= 0xE0 && b0 <= 0xEF) {
        if (i + 2 < len && (bytes[i + 1] & 0xC0) == 0x80 &&
            (bytes[i + 2] & 0xC0) == 0x80) {
          const uint32_t value = (uint32_t(b0 & 0x0F) << 12) |
                                 (uint32_t(bytes[i + 1] & 0x3F) << 6) |
                                 uint32_t(bytes[i + 2] & 0x3F);
          if (value >= 0x800 && !(value >= 0xD800 && value <= 0xDFFF)) {
            code_point = value;
            advance = 3;
          }
        }
      } else if (b0 >= 0xF0 && b0 <= 0xF4) {
        if (i + 3 < len && (bytes[i + 1] & 0xC0) == 0x80 &&
            (bytes[i + 2] & 0xC0) == 0x80 && (bytes[i + 3] & 0xC0) == 0x80) {
          const uint32_t value = (uint32_t(b0 & 0x07) << 18) |
                                 (uint32_t(bytes[i + 1] & 0x3F) << 12) |
                                 (uint32_t(bytes[i + 2] & 0x3F) << 6) |
                                 uint32_t(bytes[i + 3] & 0x3F);
          if (value >= 0x10000 && value <= 0x10FFFF) {
            code_point = value;
            advance = 4;
          }
        }
      }
      i += advance;
      if (code_point <= 0xFFFF) {
        utf16.push_back(static_cast<jchar>(code_point));
      } else {
        code_point -= 0x10000;
        utf16.push_back(static_cast<jchar>(0xD800 + (code_point >> 10)));
        utf16.push_back(static_cast<jchar>(0xDC00 + (code_point & 0x3FF)));
      }
    }
  }
  if (utf16.size() > static_cast<size_t>(std::numeric_limits<jsize>::max()))
    return nullptr;
  jstring result = utf16.empty()
      ? env->NewStringUTF("")
      : env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return nullptr;
  }
  return result;
}
jstring NewJavaStringFromUtf8(JNIEnv* env, const std::string& value) {
  return NewJavaStringFromUtf8(env, value.data(), value.size());
}
struct Session;
using android_controller::VideoPicture;
void RenderVideo(Session* s, VideoPicture picture);
struct CallbackContext {
  std::weak_ptr<Session> owner;
  bool controller;
};
struct Session : std::enable_shared_from_this<Session> {
  mobile_controller::MobileFocusTap focus_tap;
  jobject owner = nullptr;
  jmethodID event_method = nullptr, audio_method = nullptr, frame_method = nullptr, cursor_method = nullptr;
  mobile_controller::MobileMicrophone<android_controller::MicrophoneInput> microphone;
  mobile_controller::DirectConnection direct;
  mobile_controller::WindowsUnlock windows_unlock;
  MiniRtcPeerPtr* identity = nullptr;
  MiniRtcPeerPtr* controller = nullptr;
  CallbackContext identity_context{std::weak_ptr<Session>{}, false};
  CallbackContext controller_context{std::weak_ptr<Session>{}, true};
  bool proxy_remote_session = false;
  std::string host, proxy, log_path, cache_directory, identity_login, controller_login, remote;
  mobile_controller::MobileWake wake;
  std::unique_ptr<mobile_controller::DeviceTrustIdentity> trust;
  int port = 0;
  std::atomic<bool> stopping{false};
  std::atomic<bool> shutdown_done{false};
  std::atomic<uint64_t> signal_generation{0};
  std::atomic<int> signal_status{-1};
  std::atomic<int> display{0};
  std::atomic<bool> surface_ready{false};
  std::atomic<uint64_t> video_generation{0};
  std::mutex render_mutex, cursor_mutex, peer_mutex, keyboard_mutex;
  mobile_controller::MobileCursorPresentation cursor;
  RemoteCursorShape published_shape = RemoteCursorShape::default_cursor;
  std::shared_ptr<const CapturedCursorImage> published_bitmap;

  void InitContexts() {
    identity_context.owner = weak_from_this();
    controller_context.owner = weak_from_this();
  }

  // Keep event submission ordered across RTC callbacks and local input.
  void PublishCursor(bool position_update = false) {
    RemoteCursorShape shape = RemoteCursorShape::default_cursor;
    std::shared_ptr<const CapturedCursorImage> bitmap;
    CursorState state{};
    RemoteCursorPosition position{};
    float display_scale = 1.f;
    bool appearance_changed = false;
    bool valid_bitmap = false;
    {
      std::lock_guard<std::mutex> lock(cursor_mutex);
      shape = cursor.Shape();
      bitmap = cursor.Bitmap(shape);
      appearance_changed = shape != published_shape || bitmap != published_bitmap;
      // A heartbeat can confirm a position ignored during a local drag. A late
      // bitmap or shape-only packet must never replay that position as input.
      if (!appearance_changed && !position_update) return;
      state = cursor.State();
      position = HostCursorPositionFor(state, bool(bitmap));
      valid_bitmap = bitmap && bitmap->width > 0 && bitmap->height > 0 &&
          bitmap->width <= 512 && bitmap->height <= 512 &&
          bitmap->rgba.size() >= size_t(bitmap->width) * size_t(bitmap->height) * 4;
      if (appearance_changed && valid_bitmap)
        display_scale = mobile_controller::MobileCursorPresentation::DisplayScale(*bitmap);
    }
    if (stopping || !owner || !cursor_method) return;
    const CapturedCursorImage* bmp = valid_bitmap ? bitmap.get() : nullptr;
    Environment scope;
    auto* env = scope.env;
    if (!env || stopping || !owner || !cursor_method) return;
    jintArray colors = nullptr;
    if (appearance_changed && bmp) {
      const size_t pixels = size_t(bmp->width) * size_t(bmp->height);
      std::vector<jint> argb(pixels);
      for (size_t i = 0; i < argb.size(); ++i) {
        const auto* p = &bmp->rgba[i * 4];
        argb[i] = static_cast<jint>((uint32_t(p[3]) << 24) | (uint32_t(p[0]) << 16) |
                                   (uint32_t(p[1]) << 8) | p[2]);
      }
      colors = env->NewIntArray(static_cast<jsize>(pixels));
      if (!colors) {
        if (env->ExceptionCheck()) env->ExceptionClear();
      } else {
        env->SetIntArrayRegion(colors, 0, static_cast<jsize>(pixels), argb.data());
        if (env->ExceptionCheck()) {
          env->ExceptionClear();
          env->DeleteLocalRef(colors);
          colors = nullptr;
        }
      }
    }
    if (!env->ExceptionCheck() && owner && cursor_method && !stopping) {
      env->CallVoidMethod(owner, cursor_method, static_cast<jint>(shape), colors,
          bmp ? static_cast<jint>(bmp->width) : 0, bmp ? static_cast<jint>(bmp->height) : 0,
          bmp ? bmp->hotspot_x : 0, bmp ? bmp->hotspot_y : 0,
          appearance_changed && bmp ? display_scale : 1.f,
          static_cast<jboolean>(appearance_changed), static_cast<jboolean>(position_update),
          position.display_id, state.x, state.y, position.x, position.y);
    }
    if (colors) env->DeleteLocalRef(colors);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return; }
    std::lock_guard<std::mutex> lock(cursor_mutex);
    const auto current_shape = cursor.Shape();
    const auto current_bitmap = cursor.Bitmap(current_shape);
    if (current_shape == shape && current_bitmap == bitmap) {
      published_shape = shape;
      published_bitmap = bitmap;
    }
  }
  void NotePointerInput() {
    {
      std::lock_guard lock(cursor_mutex);
      cursor.NoteInput();
    }
    PublishCursor();
  }
  ANativeWindow* window = nullptr;
  uint32_t width = 0, height = 0;
  uint64_t frame_id = 0;
  int software_format = 0;
  std::optional<VideoPicture> surface_picture;
  void DetachDecoderSurface() {
    if (surface_picture) surface_picture->RenderSurface(nullptr);
    surface_picture.reset();
  }
  mobile_controller::GameInput game;
  // A touch control and the captured mouse can hold the same button. Only
  // the first press and the last release should reach the host.
  static int MouseButtonIndex(int flag) {
    return flag >= MouseFlag::left_down && flag <= MouseFlag::middle_up ? (flag - 1) / 2 : -1;
  }
  bool GameHoldsMouseButton(int flag) const {
    const int button = MouseButtonIndex(flag);
    return button >= 0 && game.Holds(-1 - button);
  }
  void GameEvent(int control, float x, float y, int binding) {
    game.Update(static_cast<mobile_controller::GameControl>(control), x, y, binding, game_pointer,
                [this](const RemoteAction& action) {
      if (action.type == mouse) {
        const int button = MouseButtonIndex(action.m.flag);
        if (button >= 0 && buttons[button] == ButtonState::relative_down) return;
      }
      Send(action.type == mouse ? kMouseStream : kKeyboardStream, action.to_json());
    });
  }
  std::set<int> pressed_keys;
  mobile_controller::MobileKeyboardMapping physical_keyboard;
  enum class ButtonState { up, absolute_down, relative_down };
  std::array<ButtonState, 3> buttons{};
  void TrackMouseButton(int flag, ButtonState down_state) {
    const int button = MouseButtonIndex(flag);
    if (button >= 0) buttons[button] = (flag & 1) ? down_state : ButtonState::up;
  }
  mobile_controller::GamePointer game_pointer;
  android_controller::LatestFrameWorker<VideoPicture> renderer{
      [this](VideoPicture picture) { RenderVideo(this, std::move(picture)); }};
  android_controller::FileTransferSession files{
      [this](const char* stream, const char* data, size_t size) {
        return controller && !stopping
            ? MiniRtcSendReliableDataFrame(controller, data, size, stream) : -1;
      },
      [this](uint32_t id, const std::string& name, double progress, bool sending,
             const std::string& path) {
        Event(10, {{"id", id}, {"name", name}, {"progress", progress},
                   {"sending", sending}, {"path", path}});
      }};

  mobile_controller::MobileFileBrowser browser{
      files,
      [this](const std::string& message) {
        return controller && !stopping &&
            MiniRtcSendReliableDataFrame(controller, message.data(), message.size(), kControlStream) == 0;
      },
      [this](const std::string& event) { Event(15, event.data(), event.size()); }};

  void Event(int type, const char* data, size_t size) {
    try {
      if (stopping || !owner || !event_method || size > 1024 * 1024) return;
      if (size > 0 && !data) return;
      Environment scope;
      if (!scope.env) return;
      jbyteArray bytes = scope.env->NewByteArray(static_cast<jsize>(size));
      if (!bytes) {
        if (scope.env->ExceptionCheck()) scope.env->ExceptionClear();
        return;
      }
      if (size > 0) {
        scope.env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(size),
                                      reinterpret_cast<const jbyte*>(data));
        if (scope.env->ExceptionCheck()) {
          scope.env->ExceptionClear();
          scope.env->DeleteLocalRef(bytes);
          return;
        }
      }
      if (owner && event_method && !stopping)
        scope.env->CallVoidMethod(owner, event_method, type, bytes);
      scope.env->DeleteLocalRef(bytes);
      if (scope.env->ExceptionCheck()) scope.env->ExceptionClear();
    } catch (...) {}
  }
  void Event(int type, const json& value) {
    try {
      const std::string data = value.dump(-1, ' ', false, json::error_handler_t::replace);
      Event(type, data.data(), data.size());
    } catch (...) {}
  }
  void Send(const char* stream, const std::string& data) {
    if (controller && !stopping && !data.empty())
      MiniRtcSendReliableDataFrame(controller, data.data(), data.size(), stream);
  }
  void Surface(JNIEnv* env, jobject surface) {
    std::lock_guard<std::mutex> lock(render_mutex);
    if (stopping && surface != nullptr) return;
    ++video_generation;
    renderer.Clear();
    DetachDecoderSurface();
    if (window) {
      ANativeWindow_release(window);
      window = nullptr;
    }
    if (surface && env) {
      window = ANativeWindow_fromSurface(env, surface);
      if (env->ExceptionCheck()) {
        env->ExceptionClear();
        if (window) {
          ANativeWindow_release(window);
          window = nullptr;
        }
      }
    }
    surface_ready = window != nullptr;
    width = height = 0;
  }
  void Shutdown() {
    if (shutdown_done.exchange(true)) return;
    try { microphone.Stop(); } catch (...) {}
    // API calls and destruction share the Java RTC executor. Release any
    // delivered input even when queued Java key-up events were cancelled.
    {
      std::lock_guard<std::mutex> keyboard_lock(keyboard_mutex);
      try {
        if (controller && !stopping) {
          GameEvent(static_cast<int>(mobile_controller::GameControl::reset), 0, 0, 0);
          for (int key : pressed_keys) {
            RemoteAction action{}; action.type = keyboard;
            action.k = {static_cast<size_t>(key), 0, false, key_up};
            Send(kKeyboardStream, action.to_json());
          }
          for (size_t button = 0; button < buttons.size(); ++button) {
            if (buttons[button] == ButtonState::up) continue;
            const auto flag = static_cast<MouseFlag>(MouseFlag::left_up + button * 2);
            if (buttons[button] == ButtonState::relative_down) {
              Send(kMouseStream, android_controller::RelativeMouseMessage(flag, 0, 0, 0));
            } else {
              RemoteAction action{};
              action.type = mouse;
              action.m = {game_pointer.x, game_pointer.y, 0, flag};
              Send(kMouseStream, action.to_json());
            }
          }
        }
      } catch (...) {}
      physical_keyboard.Reset();
      pressed_keys.clear();
    }
    stopping = true;
    MiniRtcPeerPtr* old_controller = nullptr;
    MiniRtcPeerPtr* old_identity = nullptr;
    {
      std::lock_guard<std::mutex> lock(peer_mutex);
      old_controller = controller;
      controller = nullptr;
      old_identity = identity;
      identity = nullptr;
    }
    try { renderer.Stop(); } catch (...) {}
    if (old_controller) {
      try {
        if (remote.find(':') != std::string::npos) direct.Stop();
        else MiniRtcLeaveConnection(old_controller, remote.c_str());
      } catch (...) {}
      MiniRtcDestroyPeer(&old_controller);
    }
    if (old_identity) MiniRtcDestroyPeer(&old_identity);
    try {
      std::lock_guard<std::mutex> lock(render_mutex);
      ++video_generation;
      DetachDecoderSurface();
      if (window) {
        ANativeWindow_release(window);
        window = nullptr;
      }
      surface_ready = false;
      width = height = 0;
    } catch (...) {}
  }
  ~Session() {
    Shutdown();
    try {
      std::lock_guard<std::mutex> lock(render_mutex);
      if (window != nullptr) {
        ANativeWindow_release(window);
        window = nullptr;
      }
    } catch (...) {}
    Environment scope;
    if (scope.env && owner) {
      scope.env->DeleteGlobalRef(owner);
      owner = nullptr;
      if (scope.env->ExceptionCheck()) scope.env->ExceptionClear();
    }
  }
};

void Signal(MiniRtcSignalStatus status, const char*, size_t, void* user) {
  try {
    auto* ctx = static_cast<CallbackContext*>(user);
    if (!ctx) return;
    auto s = ctx->owner.lock();
    if (!s || s->stopping) return;
    if (!ctx->controller && status == MiniRtcSignalConnected && s->identity) {
      // Report after every identity login, including reconnects. The server
      // ignores client_info sent through the temporary C- controller peer.
      constexpr char info[] =
          R"({"type":"client_info","version":"android-native","platform":"android"})";
      MiniRtcSendSignalMessage(s->identity, info, sizeof(info) - 1);
    }
    if (!ctx->controller && s->signal_status.exchange(status) != status)
      ++s->signal_generation;
    const auto generation = s->signal_generation.load();
    s->Event(1, {{"controller", ctx->controller}, {"status", status}, {"generation", generation}});
  } catch (...) {}
}
void SignalMessage(const char* data, size_t size, void* user) {
  try {
    auto* ctx = static_cast<CallbackContext*>(user);
    if (!ctx) return;
    auto s = ctx->owner.lock();
    if (!s || s->stopping) return;
    if (!data || !size || size > 1024 * 1024) return;
    const auto generation = s->signal_generation.load();
    auto message = json::parse(data, data + size, nullptr, false);
    if (!message.is_object() || !message.contains("type") || !message["type"].is_string()) return;
    const auto type = message["type"].get<std::string>();
    if (ctx->controller) {
      const bool remote_unresponsive = message.contains("error_code") &&
          message["error_code"].is_string() &&
          message["error_code"] == "REMOTE_UNRESPONSIVE";
      if (type == "join_delivery" || remote_unresponsive)
        s->Event(11, message);
      return;
    }
    if (type == "wake_device_result") s->wake.Receive(std::string_view(data, size));
    else if (type == "announcements" || type == "announcements_changed") s->Event(8, data, size);
    else if (type == "presence" || type == "presence_update") {
      message["generation"] = generation;
      s->Event(9, message);
    }
  } catch (...) {}
}
void Connection(MiniRtcConnectionStatus status, const char*, size_t, void* user) {
  try {
    auto* ctx = static_cast<CallbackContext*>(user);
    if (!ctx) return;
    auto s = ctx->owner.lock();
    if (!s || s->stopping) return;
    if (ctx->controller && !s->direct.Status(status)) s->Event(2, {{"status", status}});
  } catch (...) {}
}
void Network(const char* id, size_t size, MiniRtcTraversalMode mode,
             const MiniRtcNetTrafficStats* stats, const char*, size_t, void* user) {
  try {
    auto* ctx = static_cast<CallbackContext*>(user);
    if (!ctx) return;
    auto s = ctx->owner.lock();
    if (!s || s->stopping) return;
    if (!ctx->controller && mode == MiniRtcTraversalUnknown && id && size) {
      s->Event(3, id, size);
    } else if (ctx->controller && stats) {
      s->Event(7, android_controller::NetworkReport(*stats, mode));
    }
  } catch (...) {}
}
void Data(const char* data, size_t size, const char* sender, size_t sender_size,
          const char* stream, size_t stream_size, void* user) {
  try {
    auto* ctx = static_cast<CallbackContext*>(user);
    if (!ctx) return;
    auto s = ctx->owner.lock();
    if (!s || s->stopping) return;
    if (!ctx->controller || !data || !stream || size > kMaxClipboardBytes) return;
    const std::string name(stream, stream_size);
    if (name == kFileStream) { s->files.Receive(data, size); return; }
    if (name == kFileFeedbackStream) { s->files.Ack(data, size); return; }
    if (name == kMouseStream || name == kCursorImageStream) {
      if (size > kMaxCursorImageBase64 + 1024) return;
      RemoteAction action{};
      if (action.from_json(std::string(data, size))) {
        struct ActionClean {
          RemoteAction& action;
          ~ActionClean() { FreeRemoteAction(action); }
        } clean{action};
        if (action.type == ControlType::cursor_image) {
          {
            std::lock_guard lock(s->cursor_mutex);
            s->cursor.Store(action.cursor_bitmap);
          }
          s->PublishCursor();
        } else if (name == kMouseStream && action.type == ControlType::cursor_state) {
          bool observed = false;
          {
            std::lock_guard lock(s->cursor_mutex);
            observed = s->cursor.Observe(action.cs);
          }
          if (observed) s->PublishCursor(action.cs.position_update);
        }
      }
      return;
    }
    if (name == kControlStream) {
      // 方案 B：按键方案中转存档同步信封（type == "keymap_vault"），直接抛给 Java 层处理。
      if (size > 0 && size <= 60000 &&
          std::string_view(data, size).find("keymap_vault") != std::string_view::npos) {
        auto parsed = json::parse(data, data + size, nullptr, false);
        if (parsed.is_object() && parsed.value("type", json{}) == "keymap_vault") {
          s->Event(16, data, size);
          return;
        }
      }
      // Serialize browser replies with UI requests and timers on NativeSession.RTC.
      if (mobile_controller::MobileFileBrowser::MayHandle(std::string_view(data, size))) {
        s->Event(14, data, size);
        return;
      }
      if (!s->trust) return;
      const auto login = s->controller_login.size() >= 2
          ? s->controller_login.substr(2) : std::string{};
      const auto response = s->windows_unlock.Handle(std::string_view(data, size), *s->trust,
          login, "CrossDesk Android", s->direct);
      if (!response.reply.empty()) s->Send(kControlStream, response.reply);
      if (!response.event.empty())
        s->Event(13, {{"state", response.event}, {"target", response.target}, {"blank", response.allow_blank}});
      if (response.consumed) return;
      RemoteAction action{};
      if (action.from_json(std::string(data, size))) {
        struct ActionClean {
          RemoteAction& action;
          ~ActionClean() { FreeRemoteAction(action); }
        } clean{action};
        if (action.type == ControlType::host_infomation) {
          {
            std::lock_guard lock(s->cursor_mutex);
            s->cursor.platform = action.i.platform;
          }
          s->PublishCursor();
        }
        if (action.type == microphone_status) {
          if (sender) s->microphone.Reply(std::string_view(sender, sender_size), action.microphone);
          return;
        }
        if (action.type == ControlType::host_infomation) {
          auto message = json::parse(action.to_json(), nullptr, false);
          if (!message.is_discarded() && message.is_object()) {
            const auto offer = mobile_controller::MobileWake::Offer(std::string_view(data, size));
            if (!offer.empty()) {
              auto parsed_offer = json::parse(offer, nullptr, false);
              if (!parsed_offer.is_discarded() &&
                  message.contains("host_info") && message["host_info"].is_object())
                message["host_info"]["wake_on_lan"] = std::move(parsed_offer);
            }
            s->Event(4, message);
          }
        } else {
          const auto message = action.to_json();
          s->Event(4, message.data(), message.size());
        }
      }
    }
    if (name == kClipboardStream && web_clipboard::ValidText({data, size}, kMaxClipboardBytes))
      s->Event(6, data, size);
  } catch (...) {}
}
void Audio(const char* data, size_t size, const char*, size_t,
           const char* stream, size_t stream_size, void* user) {
  try {
    auto* ctx = static_cast<CallbackContext*>(user);
    if (!ctx) return;
    auto s = ctx->owner.lock();
    if (!s || s->stopping) return;
    if (!system_audio::IsSystemStream(stream, stream_size)) return;
    if (!ctx->controller || !data || !system_audio::ValidPcmSize(size)) return;
    if (!s->owner || !s->audio_method) return;
    Environment scope;
    if (!scope.env) return;
    auto bytes = scope.env->NewByteArray(static_cast<jsize>(size));
    if (!bytes) {
      if (scope.env->ExceptionCheck()) scope.env->ExceptionClear();
      return;
    }
    scope.env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(size),
                                  reinterpret_cast<const jbyte*>(data));
    if (scope.env->ExceptionCheck()) {
      scope.env->ExceptionClear();
      scope.env->DeleteLocalRef(bytes);
      return;
    }
    if (s->owner && s->audio_method && !s->stopping)
      scope.env->CallVoidMethod(s->owner, s->audio_method, bytes);
    scope.env->DeleteLocalRef(bytes);
    if (scope.env->ExceptionCheck()) scope.env->ExceptionClear();
  } catch (...) {}
}
void Video(const MiniRtcVideoFrame* frame, const char*, size_t,
           const char* stream, size_t stream_size, void* user) {
  try {
    auto* ctx = static_cast<CallbackContext*>(user);
    if (!ctx) return;
    auto s = ctx->owner.lock();
    if (!s || s->stopping) return;
    if (!ctx->controller || !s->surface_ready || !frame || !stream ||
        std::string(stream, stream_size) != MakeDisplayStreamId(s->display.load())) return;
    const auto generation = s->video_generation.load();
    auto picture = VideoPicture::RetainOrCopy(*frame, generation);
    if (picture) s->renderer.Submit(std::move(*picture));
  } catch (...) {}
}
// android.graphics.ImageFormat.YV12 uses Y, V, U planes with aligned chroma rows.
constexpr int kYv12 = 0x32315659;
using SetWindowDataSpace = int32_t (*)(ANativeWindow*, int32_t);

bool ConfigureSoftwareWindow(ANativeWindow* window, const VideoPicture& picture, int format) {
  // Android 8 lacks the dataspace setter. Use the RGB path on those devices.
  static const auto set_space = reinterpret_cast<SetWindowDataSpace>(
      dlsym(RTLD_DEFAULT, "ANativeWindow_setBuffersDataSpace"));
  if (format == kYv12 && !set_space) return false;
  if (ANativeWindow_setBuffersGeometry(window, picture.width, picture.height, format) != 0) return false;
  if (format == kYv12) return set_space(window, ADATASPACE_BT601_625) == 0;
  if (set_space) set_space(window, ADATASPACE_UNKNOWN);
  return true;
}

bool PostSoftwarePicture(ANativeWindow* window, const VideoPicture& picture, int format) {
  ANativeWindow_Buffer buffer{};
  if (ANativeWindow_lock(window, &buffer, nullptr) != 0) return false;
  const int w = picture.width, h = picture.height;
  auto* bits = static_cast<uint8_t*>(buffer.bits);
  int result = -1;
  if (bits && buffer.format == format && buffer.width == w && buffer.height == h && buffer.stride >= w) {
    if (format == kYv12 && buffer.stride % 16 == 0) {
      const int chroma_stride = (buffer.stride / 2 + 15) & ~15;
      auto* v = bits + size_t(buffer.stride) * h;
      auto* u = v + size_t(chroma_stride) * (h / 2);
      result = libyuv::NV12ToI420(picture.Y(), picture.YStride(), picture.UV(), picture.UVStride(),
                                  bits, buffer.stride, u, chroma_stride, v, chroma_stride, w, h);
    } else if (format == WINDOW_FORMAT_RGBA_8888 && buffer.stride <= INT_MAX / 4) {
      result = libyuv::NV12ToABGR(picture.Y(), picture.YStride(), picture.UV(), picture.UVStride(),
                                  bits, buffer.stride * 4, w, h);
    }
  }
  return ANativeWindow_unlockAndPost(window) == 0 && result == 0;
}

void RenderVideo(Session* s, VideoPicture picture) {
  try {
    if (!s) return;
    const auto w = picture.width, h = picture.height;
    std::lock_guard<std::mutex> lock(s->render_mutex);
    if (s->stopping || !s->window || picture.generation != s->video_generation) return;
    const bool size_changed = s->width != w || s->height != h;
    if (picture.IsSurface()) {
      if (picture.RenderSurface(s->window) != 0) return;
      // Keep a consumed token to detach the codec before Surface destruction,
      // monitor switching, or CPU rendering after a software fallback.
      s->surface_picture = picture;
    } else {
      const bool was_surface = s->surface_picture.has_value();
      s->DetachDecoderSurface();
      if (size_changed || was_surface || !s->software_format) {
        s->software_format = ConfigureSoftwareWindow(s->window, picture, kYv12) ? kYv12 : 0;
      }
      // Some gralloc implementations accept YV12 geometry but refuse a CPU lock.
      // Retry the same frame in RGBA and remember the working layout.
      if (s->software_format != kYv12 || !PostSoftwarePicture(s->window, picture, kYv12)) {
        if (s->software_format != WINDOW_FORMAT_RGBA_8888 &&
            !ConfigureSoftwareWindow(s->window, picture, WINDOW_FORMAT_RGBA_8888)) return;
        s->software_format = WINDOW_FORMAT_RGBA_8888;
        if (!PostSoftwarePicture(s->window, picture, s->software_format)) return;
      }
    }
    // The latest-frame worker owns this thread and joins it before peer teardown.
    // Keep it attached across statistics callbacks and detach at thread exit.
    thread_local Environment scope;
    if (size_changed) {
      s->width = w; s->height = h;
      s->Event(5, {{"width", w}, {"height", h}, {"display", s->display.load()}});
    }
    // Measure through display submission, using MiniRTC's calibrated capture clock.
    const auto now = MiniRtcGetSystemTimeMicros(s->controller);
    const double latency = android_controller::VideoLatencyMilliseconds(
        picture.captured_us, picture.received_us, now);
    if (scope.env && s->owner && s->frame_method && !s->stopping) {
      scope.env->CallVoidMethod(s->owner, s->frame_method, static_cast<jlong>(++s->frame_id), latency, static_cast<jint>(w), static_cast<jint>(h));
      if (scope.env->ExceptionCheck()) scope.env->ExceptionClear();
    }
  } catch (...) {}
}
MiniRtcParams Parameters(Session* s, bool controller) {
  MiniRtcParams p{};
  std::snprintf(p.signal_server_ip, sizeof(p.signal_server_ip), "%s", s->host.c_str());
  std::snprintf(p.log_path, sizeof(p.log_path), "%s", s->log_path.c_str());
  p.signal_server_port = s->port;
  p.hardware_acceleration = true;
  // MediaCodec returns retained Surface buffers; software fallback returns
  // pooled CPU NV12 with the same ownership contract.
  p.native_video_output = controller;
  p.turn_mode = MiniRtcTurnAutoUdpTcp;
  p.enable_srtp = true;
  p.video_content_type = MiniRtcVideoContentTypeScreenContent;
  p.video_quality = MiniRtcVideoQualityMedium;
  p.video_frame_rate = 30;
  p.video_degradation_preference = MiniRtcVideoDegradationPreferenceMaintainResolution;
  p.on_signal_status = Signal; p.on_connection_status = Connection;
  p.on_signal_message = SignalMessage;
  p.on_net_status_report = Network; p.on_receive_data_buffer = Data;
  p.on_receive_video_frame = Video; p.on_receive_audio_buffer = Audio;
  p.user_id = (controller ? s->controller_login : s->identity_login).c_str();
  p.user_data = controller ? &s->controller_context : &s->identity_context;
  return p;
}
std::mutex g_sessions_mutex;
std::unordered_map<jlong, std::shared_ptr<Session>> g_sessions;
jlong g_next_handle = 1;
jlong RegisterSession(std::shared_ptr<Session> s) {
  std::lock_guard<std::mutex> lock(g_sessions_mutex);
  jlong handle = 0;
  do {
    if (g_next_handle <= 0) g_next_handle = 1;
    handle = g_next_handle;
    g_next_handle = (g_next_handle == std::numeric_limits<jlong>::max())
        ? 1 : g_next_handle + 1;
  } while (handle == 0 || g_sessions.find(handle) != g_sessions.end());
  g_sessions.emplace(handle, std::move(s));
  return handle;
}
std::shared_ptr<Session> LookupSession(jlong handle) {
  if (handle == 0) return nullptr;
  std::lock_guard<std::mutex> lock(g_sessions_mutex);
  auto it = g_sessions.find(handle);
  return it == g_sessions.end() ? nullptr : it->second;
}
std::shared_ptr<Session> RemoveSession(jlong handle) {
  if (handle == 0) return nullptr;
  std::lock_guard<std::mutex> lock(g_sessions_mutex);
  auto it = g_sessions.find(handle);
  if (it == g_sessions.end()) return nullptr;
  auto s = std::move(it->second);
  g_sessions.erase(it);
  return s;
}
} // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* java_vm, void*) {
  try {
    vm = java_vm;
    if (!java_vm) return JNI_ERR;
    if (MiniRtcSetAndroidJavaVm(java_vm) != 0) return JNI_ERR;
    return JNI_VERSION_1_6;
  } catch (...) { return JNI_ERR; }
}
#define JNI_METHOD(name) Java_cn_crossdesk_mobile_NativeSession_##name
extern "C" JNIEXPORT jstring JNICALL JNI_METHOD(nGenerateTrustKey)(JNIEnv* env, jclass) {
  try {
    auto seed = mobile_controller::DeviceTrustIdentity::GeneratePrivateKey();
    struct Clean { std::string& value; ~Clean() { mobile_controller::DeviceTrustIdentity::ClearSecret(value); } } clean{seed};
    return NewJavaStringFromUtf8(env, seed);
  } catch (...) { return nullptr; }
}
extern "C" JNIEXPORT jstring JNICALL JNI_METHOD(nTrustInfo)(
    JNIEnv* env, jclass, jstring key, jstring device_id) {
  try {
    auto seed = String(env, key);
    // Clean the temporary JNI copy even when key validation fails.
    struct Clean { std::string& value; ~Clean() { mobile_controller::DeviceTrustIdentity::ClearSecret(value); } } clean{seed};
    mobile_controller::DeviceTrustIdentity trust(seed);
    const auto info = json{{"pairing", trust.PairingInfo(String(env, device_id), "CrossDesk Android")},
                           {"fingerprint", trust.Fingerprint()}}.dump();
    return NewJavaStringFromUtf8(env, info);
  } catch (...) { return nullptr; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nValidAppVersion)(
    JNIEnv* env, jclass, jstring version) {
  try {
    if (!env || !version) return false;
    const jsize length = env->GetStringUTFLength(version);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    return length < 64 && crossdesk::IsValidAppVersion(String(env, version));
  } catch (...) { return false; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nHasAppUpdate)(
    JNIEnv* env, jclass, jstring version, jbyteArray release_json) {
  try {
    if (!env || !release_json) return false;
    const auto size = env->GetArrayLength(release_json);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    if (size <= 0 || size > 256 * 1024) return false;
    std::string data(size, '\0');
    env->GetByteArrayRegion(release_json, 0, size, reinterpret_cast<jbyte*>(data.data()));
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    const auto latest = crossdesk::ParseVersionInfoJSON(data);
    return latest && crossdesk::AvailableAppUpdate(String(env, version), *latest).has_value();
  } catch (...) { return false; }
}
extern "C" JNIEXPORT jstring JNICALL JNI_METHOD(nCheckMobileUpdate)(
    JNIEnv* env, jclass, jstring version, jbyteArray release_json) {
  try {
    if (!env || !version || !release_json) return nullptr;
    const auto size = env->GetArrayLength(release_json);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return nullptr; }
    if (size <= 0 || size > 256 * 1024) return nullptr;
    std::string data(size, '\0');
    env->GetByteArrayRegion(release_json, 0, size, reinterpret_cast<jbyte*>(data.data()));
    if (env->ExceptionCheck()) { env->ExceptionClear(); return nullptr; }
    const auto result = crossdesk::CheckPlatformAppUpdate(
        String(env, version), data, "android-arm64");
    return result ? NewJavaStringFromUtf8(env, *result) : nullptr;
  } catch (...) { return nullptr; }
}
extern "C" JNIEXPORT jlong JNICALL JNI_METHOD(nCreate)(
    JNIEnv* env, jclass, jobject owner, jstring host, jint port, jstring identity,
    jstring log_path, jstring certificates, jstring trust_key, jboolean controller_only) {
  try {
    if (!env || !owner || !host || !identity || !log_path || !trust_key) return 0;
    auto s = std::make_shared<Session>();
    s->InitContexts();
    s->owner = env->NewGlobalRef(owner);
    if (!s->owner) {
      if (env->ExceptionCheck()) env->ExceptionClear();
      return 0;
    }
    {
      auto cls = env->GetObjectClass(owner);
      if (!cls) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return 0;
      }
      struct ClassClean {
        JNIEnv* env;
        jclass cls;
        ~ClassClean() {
          if (env && cls) env->DeleteLocalRef(cls);
          if (env && env->ExceptionCheck()) env->ExceptionClear();
        }
      } cls_clean{env, cls};
      s->event_method = env->GetMethodID(cls, "onNativeEvent", "(I[B)V");
      s->cursor_method = env->GetMethodID(cls, "onNativeCursor", "(I[IIIIIFZZIFFFF)V");
      s->audio_method = env->GetMethodID(cls, "onNativeAudio", "([B)V");
      s->frame_method = env->GetMethodID(cls, "onNativeVideoFrame", "(JDII)V");
      if (!s->event_method || !s->cursor_method || !s->audio_method || !s->frame_method) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return 0;
      }
      auto proxy_field = env->GetFieldID(cls, "signalingProxy", "Ljava/lang/String;");
      if (!proxy_field) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return 0;
      }
      auto full = env->GetFieldID(cls, "proxyRemoteSession", "Z");
      if (!full) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return 0;
      }
      s->proxy_remote_session = env->GetBooleanField(owner, full);
      if (env->ExceptionCheck()) { env->ExceptionClear(); return 0; }
      auto proxy = static_cast<jstring>(env->GetObjectField(owner, proxy_field));
      if (env->ExceptionCheck()) {
        env->ExceptionClear();
        if (proxy) env->DeleteLocalRef(proxy);
        return 0;
      }
      if (!proxy) return 0;
      s->proxy = String(env, proxy);
      env->DeleteLocalRef(proxy);
      if (env->ExceptionCheck()) { env->ExceptionClear(); return 0; }
      auto cache_field = env->GetFieldID(cls, "cacheDirectory", "Ljava/lang/String;");
      if (!cache_field) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return 0;
      }
      auto cache = static_cast<jstring>(env->GetObjectField(owner, cache_field));
      if (env->ExceptionCheck()) {
        env->ExceptionClear();
        if (cache) env->DeleteLocalRef(cache);
        return 0;
      }
      if (!cache) return 0;
      s->cache_directory = String(env, cache);
      env->DeleteLocalRef(cache);
      if (env->ExceptionCheck()) { env->ExceptionClear(); return 0; }
    }
    s->host = String(env, host); s->port = port;
    s->identity_login = String(env, identity); s->log_path = String(env, log_path);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return 0; }
    auto seed = String(env, trust_key);
    struct Clean { std::string& value; ~Clean() { mobile_controller::DeviceTrustIdentity::ClearSecret(value); } } clean{seed};
    s->trust = std::make_unique<mobile_controller::DeviceTrustIdentity>(seed);
    // The bundle is exported from Android's default TrustManager, never the
    // build machine's certificate store. MiniRTC on Android explicitly
    // loads this path: OpenSSL's default loader ignores SSL_CERT_FILE in an
    // Android app process (AT_SECURE=1). Chain and hostname checks stay enabled.
    const auto bundle = String(env, certificates);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return 0; }
    // An ID-based controller starts after the identity peer has configured TLS.
    if (!controller_only && (bundle.empty() || setenv("SSL_CERT_FILE", bundle.c_str(), 1) != 0))
      throw std::runtime_error("Unable to configure Android trust bundle");
    // MiniRTC's diagnostic log includes login identities. Keep credentials
    // solely in Keystore-backed storage; do not persist its session logging.
    if (MiniRtcConfigureLogging(MiniRtcLogOff, nullptr, nullptr) != 0)
      throw std::runtime_error("Unable to configure MiniRTC logging");
    if (controller_only) return RegisterSession(s);
    auto params = Parameters(s.get(), false);
    s->identity = mobile_controller::CreateIdPeer(params, s->proxy, s->proxy_remote_session,
                                                 s->cache_directory.c_str());
    if (!s->identity) return 0;
    MiniRtcSetDiagnosticDirectory(s->identity, (std::filesystem::path(s->log_path).parent_path() / "diagnostics").c_str());
    const auto announcement_cache = std::filesystem::path(s->log_path).parent_path() / "announcement_catalog";
    MiniRtcSetAnnouncementCacheDirectory(s->identity, announcement_cache.c_str());
    if (MiniRtcInit(s->identity) != 0) return 0;
    return RegisterSession(s);
  } catch (...) { return 0; }
}
extern "C" JNIEXPORT jstring JNICALL JNI_METHOD(diagnosticReport)(
    JNIEnv* env, jclass, jstring directory, jstring host, jint port, jboolean failure) {
  try {
    if (!env) return nullptr;
    char report[2048]{};
    MiniRtcReadDiagnosticReport(String(env, directory).c_str(), String(env, host).c_str(),
                                port, failure, report, sizeof(report));
    return NewJavaStringFromUtf8(env, report, strnlen(report, sizeof(report)));
  } catch (...) { return nullptr; }
}

extern "C" JNIEXPORT jstring JNICALL JNI_METHOD(normalizeProxy)(JNIEnv* env, jclass, jstring input, jboolean full) {
  try {
    if (!env) return nullptr;
    const auto value = String(env, input);
    char url[MiniRtcSignalingProxyCapacity]{};
    const auto normalize = full ? MiniRtcNormalizeNetworkProxy : MiniRtcNormalizeSignalingProxy;
    if (normalize(value.data(), value.size(), url, sizeof(url)) != 0) return nullptr;
    url[sizeof(url) - 1] = '\0';
    return NewJavaStringFromUtf8(env, url, strnlen(url, sizeof(url)));
  } catch (...) { return nullptr; }
}
extern "C" JNIEXPORT jstring JNICALL JNI_METHOD(directEndpoint)(JNIEnv* env, jclass, jstring input) {
  try {
    if (!env) return nullptr;
    auto endpoint = mobile_controller::DirectConnection::Endpoint(String(env, input));
    return NewJavaStringFromUtf8(env, endpoint);
  } catch (...) { return nullptr; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(isDomainEndpoint)(JNIEnv* env, jclass, jstring input) {
  try {
    if (!env) return false;
    return mobile_controller::DirectConnection::IsDomain(String(env, input));
  } catch (...) { return false; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nConnect)(
    JNIEnv* env, jclass, jlong handle, jstring identity, jstring remote, jstring password, jstring expectedKey, jboolean saved, jboolean force_relay, jboolean unlock) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->controller || s->stopping) return false;
    s->controller_login = "C-" + String(env, identity);
    s->remote = String(env, remote);
    s->windows_unlock.Start(unlock, s->host, s->port, s->remote);
    auto params = Parameters(s.get(), true);
    if (force_relay && s->remote.find(':') == std::string::npos) params.turn_mode = MiniRtcTurnForceUdpTcp;
    const bool is_direct = s->remote.find(':') != std::string::npos;
    MiniRtcPeerPtr* new_peer = is_direct
        ? MiniRtcCreatePeer(&params)
        : mobile_controller::CreateIdPeer(params, s->proxy, s->proxy_remote_session,
                                          s->cache_directory.c_str());
    if (!new_peer) return false;
    bool rejected = false;
    {
      std::lock_guard<std::mutex> lock(s->peer_mutex);
      if (s->stopping || s->controller) {
        rejected = true;
      } else {
        s->controller = new_peer;
      }
    }
    if (rejected) {
      MiniRtcDestroyPeer(&new_peer);
      return false;
    }
    MiniRtcSetDiagnosticDirectory(new_peer, (std::filesystem::path(s->log_path).parent_path() / "diagnostics").c_str());
    system_audio::Register(new_peer, kAudioStream);
    MiniRtcAddAudioStream(new_peer, kMicrophoneStream);
    MiniRtcAddDataStream(new_peer, kDataStream, false);
    for (const char* name : {kMouseStream, kKeyboardStream, kControlStream,
                            kCursorImageStream, kClipboardStream, kFileStream, kFileFeedbackStream}) MiniRtcAddDataStream(new_peer, name, true);
    if (s->remote.find(':') != std::string::npos) {
      std::weak_ptr<Session> weak = s->weak_from_this();
      return s->direct.Start(new_peer, s->remote, String(env, password),
          String(env, expectedKey), saved, [weak](MiniRtcConnectionStatus status, const std::string& detail) {
            try {
              if (auto locked = weak.lock(); locked && !locked->stopping) {
                locked->Event(2, {{"status", status}, {"detail", detail}});
              }
            } catch (...) {}
          });
    }
    if (MiniRtcInit(new_peer) != 0) return false;
    const auto join = s->remote + "@" + String(env, password);
    return MiniRtcJoinConnection(new_peer, join.c_str()) == 0;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nWindowsUnlock)(
    JNIEnv* env, jclass, jlong handle, jstring target, jbyteArray password, jboolean blank) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->controller || s->stopping || !password) return false;
    const auto size = env->GetArrayLength(password);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    if (size < 0 || size > 1024) return false;
    std::string bytes(size, '\0');
    struct Clean { std::string& value; ~Clean() { mobile_controller::DeviceTrustIdentity::ClearSecret(value); } } clean{bytes};
    if (size) env->GetByteArrayRegion(password, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    const auto packet = s->windows_unlock.Submit(String(env, target), bytes, blank);
    return !packet.empty() && MiniRtcSendReliableDataFrame(s->controller, packet.data(), packet.size(),
                                                            kControlStream) == 0;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT void JNICALL JNI_METHOD(nReady)(JNIEnv* env, jclass, jlong handle, jstring version, jbyteArray preferences) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->controller || s->stopping) return;
    auto action = MakeHostInformation("CrossDesk Android", {}, true, String(env, version), HostPlatform::Android);
    struct ActionClean { RemoteAction& action; ~ActionClean() { FreeRemoteAction(action); } } clean{action};
    action.i.supports_video_codec_status = true;
    action.i.supports_cursor_image = true;
    if (preferences) {
      const auto size = env->GetArrayLength(preferences);
      if (env->ExceptionCheck()) env->ExceptionClear();
      else if (size > 0 && size <= 65536) {
        std::string bytes(size, '\0');
        env->GetByteArrayRegion(preferences, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
        if (env->ExceptionCheck()) env->ExceptionClear();
        else ParseDisplayResolutionPreferences(bytes, action.preferred_display_resolutions);
      }
    }
    s->Send(kControlStream, mobile_controller::DeviceTrustIdentity::Advertise(action.to_json()));
  } catch (...) {}
}
extern "C" JNIEXPORT void JNICALL JNI_METHOD(nTouch)(
    JNIEnv* env, jclass, jlong handle, jint display, jfloatArray values, jboolean pen, jint focus_request) {
  try {
    auto session = LookupSession(handle);
    if (!session || session->stopping || !values) return;
    const int count = env->GetArrayLength(values);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return; }
    float points[4 * kMaxTouchContacts]{};
    const int stride = pen ? 8 : 4;
    if (count < 0 || (pen && count != stride) || count % stride || count > 4 * kMaxTouchContacts) return;
    env->GetFloatArrayRegion(values, 0, count, points);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return; }
    RemoteAction frame{};
    frame.type = touch_frame;
    frame.touch_display = display;
    for (int i = 0; i < count; i += stride) {
      TouchContact p{int(points[i]), TouchPhase(int(points[i+1])), points[i+2], points[i+3]};
      if (pen) p.pen = PenSample{points[i+4], int(points[i+5]), int(points[i+6]), int(points[i+7])};
      frame.contacts.push_back(p);
    }
    session->focus_tap.Observe(frame, focus_request);
    session->Send(kMouseStream, frame.to_json());
  } catch (...) {}
}
extern "C" JNIEXPORT void JNICALL JNI_METHOD(nPointer)(
    JNIEnv*, jclass, jlong handle, jfloat x, jfloat y, jint flag, jint wheel, jboolean compatibility_click, jint focus_request) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping || flag < 0 || flag > 8) return;
    RemoteAction action{}; action.type = mouse;
    action.m = {std::clamp(x, 0.f, 1.f), std::clamp(y, 0.f, 1.f), wheel, static_cast<MouseFlag>(flag)};
    action.mouse_click_compatibility = compatibility_click;
    s->focus_tap.Observe(action, focus_request);
    s->game_pointer.x = action.m.x; s->game_pointer.y = action.m.y;
    s->NotePointerInput();
    s->TrackMouseButton(flag, Session::ButtonState::absolute_down);
    s->Send(kMouseStream, action.to_json());
  } catch (...) {}
}
extern "C" JNIEXPORT jstring JNICALL JNI_METHOD(gameLayout)(JNIEnv* env, jclass, jbyteArray request) {
  try {
    if (!env || !request) return nullptr;
    const auto size = env->GetArrayLength(request);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return nullptr; }
    if (size < 0 || size > 64 * 1024) return nullptr;
    std::string bytes(size, '\0');
    if (size) env->GetByteArrayRegion(request, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) { env->ExceptionClear(); return nullptr; }
    return NewJavaStringFromUtf8(env, mobile_controller::UpdateGameLayout(bytes));
  } catch (...) { return nullptr; }
}
extern "C" JNIEXPORT void JNICALL JNI_METHOD(nGameInput)(
    JNIEnv*, jclass, jlong handle, jint control, jfloat x, jfloat y, jint binding, jboolean relative) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping) return;
    s->game_pointer.relative = relative;
    s->GameEvent(control, x, y, binding);
  } catch (...) {}
}
extern "C" JNIEXPORT void JNICALL JNI_METHOD(nPointerRelative)(
    JNIEnv*, jclass, jlong handle, jint flag, jfloat dx, jfloat dy, jint wheel) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping) return;
    const std::string message = android_controller::RelativeMouseMessage(flag, dx, dy, wheel);
    if (message.empty()) return;
    s->NotePointerInput();
    s->TrackMouseButton(flag, Session::ButtonState::relative_down);
    if (!s->GameHoldsMouseButton(flag)) s->Send(kMouseStream, message);
  } catch (...) {}
}
extern "C" JNIEXPORT jstring JNICALL JNI_METHOD(keyboardMapping)(JNIEnv* env, jclass, jstring request) {
  try {
    if (!env) return nullptr;
    const auto result = mobile_controller::UpdateKeyboardMapping(String(env, request));
    return NewJavaStringFromUtf8(env, result);
  } catch (...) { return nullptr; }
}

static void SendKey(Session* s, int key, bool down) {
  if (!s) return;
  RemoteAction action{}; action.type = keyboard;
  action.k = {static_cast<size_t>(key), 0, false, down ? key_down : key_up};
  if (down) s->pressed_keys.insert(key); else s->pressed_keys.erase(key);
  s->Send(kKeyboardStream, action.to_json());
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(nKey)(JNIEnv*, jclass, jlong handle, jint key, jboolean down) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping || key <= 0) return;
    std::lock_guard<std::mutex> keyboard_lock(s->keyboard_mutex);
    if (s->physical_keyboard.ApplyRaw(static_cast<size_t>(key), down))
      SendKey(s.get(), key, down);
  } catch (...) {}
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(nPhysicalKey)(
    JNIEnv* env, jclass, jlong handle, jint key, jboolean down, jstring profile, jboolean swap) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping || key <= 0 || key > 255) return;
    std::lock_guard<std::mutex> keyboard_lock(s->keyboard_mutex);
    const auto profile_value = String(env, profile);
    for (const auto& edge : s->physical_keyboard.Apply(key, down, profile_value, swap))
      SendKey(s.get(), edge.key.key_value, edge.down);
  } catch (...) {}
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(nText)(JNIEnv* env, jclass, jlong handle, jbyteArray bytes) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping || !bytes) return;
    const auto size = env->GetArrayLength(bytes);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return; }
    if (size <= 0 || static_cast<size_t>(size) > kMaxTextInputBytes) return;
    RemoteAction action{}; action.type = text_input;
    action.text.resize(size);
    env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(action.text.data()));
    if (env->ExceptionCheck()) { env->ExceptionClear(); return; }
    if (action.text.find('\0') != std::string::npos) return;
    // Java supplies standard UTF-8, including supplementary Unicode characters.
    s->Send(kKeyboardStream, action.to_json());
  } catch (...) {}
}
extern "C" JNIEXPORT void JNICALL JNI_METHOD(nControl)(
    JNIEnv*, jclass, jlong handle, jint type, jint value, jboolean follow) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping) return;
    RemoteAction action{};
    if (type == display_id && value >= 0 && value < kMaxResolutionDisplays) {
      { std::lock_guard<std::mutex> lock(s->render_mutex); s->display = value; ++s->video_generation; s->renderer.Clear(); s->DetachDecoderSurface(); s->width = s->height = 0; }
      if (follow) return;
      action.type = display_id; action.d = value;
    } else if (type == audio_capture) {
      action.type = audio_capture; action.a = value != 0;
    } else return;
    s->Send(kControlStream, action.to_json());
  } catch (...) {}
}
extern "C" JNIEXPORT void JNICALL JNI_METHOD(nMicrophone)(
    JNIEnv*, jclass, jlong handle, jlong request, jboolean windows) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping) return;
    if (!request) { s->microphone.Stop(); return; }
    auto id = s->remote.find(':') == std::string::npos ? s->remote : s->direct.RemotePeerId();
    std::weak_ptr<Session> weak = s->weak_from_this();
    s->microphone.Start(s->controller, std::move(id), request, windows,
        [weak](uint32_t id, bool sharing, const char* error) {
          try {
            if (auto locked = weak.lock(); locked && !locked->stopping) {
              locked->Event(12, {{"request", id}, {"sharing", sharing},
                                 {"error", error ? error : ""}});
            }
          } catch (...) {}
        });
  } catch (...) {}
}
extern "C" JNIEXPORT jint JNICALL JNI_METHOD(nTickMicrophone)(JNIEnv*, jclass, jlong handle) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping) return 0;
    s->microphone.Tick();
    return s->microphone.pending() ? s->microphone.pollDelayMs() : 0;
  } catch (...) { return 0; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nVideoSettings)(
    JNIEnv*, jclass, jlong handle, jint quality, jint rate, jint preference, jlong request_id) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->controller || s->stopping || request_id < 0 || request_id > UINT32_MAX) return false;
    const auto data = android_controller::VideoSettingsMessage(quality, rate, preference, static_cast<uint32_t>(request_id), 0);
    if (data.empty()) return false;
    return MiniRtcSendReliableDataFrame(s->controller, data.data(), data.size(), kControlStream) == 0;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nVideoSettingsEx)(
    JNIEnv*, jclass, jlong handle, jint quality, jint rate, jint preference,
    jint max_bitrate_bps, jlong request_id) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->controller || s->stopping || request_id < 0 || request_id > UINT32_MAX) return false;
    const auto data = android_controller::VideoSettingsMessage(
        quality, rate, preference, static_cast<uint32_t>(request_id), max_bitrate_bps);
    if (data.empty()) return false;
    return MiniRtcSendReliableDataFrame(s->controller, data.data(), data.size(), kControlStream) == 0;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nDisconnectLock)(JNIEnv*, jclass, jlong handle, jlong request_id) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->controller || s->stopping || request_id <= 0 || request_id > UINT32_MAX) return false;
    const auto data = mobile_controller::DisconnectLockMessage(static_cast<uint32_t>(request_id));
    return MiniRtcSendReliableDataFrame(s->controller, data.data(), data.size(), kControlStream) == 0;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nDisplayResolution)(
    JNIEnv* env, jclass, jlong handle, jint display_id, jstring display_key,
    jint width, jint height, jlong request_id) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->controller || s->stopping || request_id <= 0 || request_id > UINT32_MAX) return false;
    const auto data = mobile_controller::DisplayResolutionMessage(
        display_id, String(env, display_key), width, height, static_cast<uint32_t>(request_id));
    return !data.empty() && MiniRtcSendReliableDataFrame(
        s->controller, data.data(), data.size(), kControlStream) == 0;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nSecureAttention)(JNIEnv*, jclass, jlong handle) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->controller || s->stopping) return false;
    const auto data = android_controller::SecureAttentionMessage();
    return MiniRtcSendReliableDataFrame(s->controller, data.data(), data.size(), kControlStream) == 0;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nLockWorkstation)(JNIEnv*, jclass, jlong handle) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->controller || s->stopping) return false;
    const auto data = android_controller::LockWorkstationMessage();
    return MiniRtcSendReliableDataFrame(s->controller, data.data(), data.size(), kControlStream) == 0;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nPrivacy)(
    JNIEnv*, jclass, jlong handle, jint flag, jboolean block_input) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->controller || s->stopping) return false;
    const auto data = android_controller::PrivacyMessage(flag, block_input);
    return !data.empty() &&
        MiniRtcSendReliableDataFrame(s->controller, data.data(), data.size(), kControlStream) == 0;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT void JNICALL JNI_METHOD(nFileDirectory)(JNIEnv* env, jclass, jlong handle, jstring directory) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping) return;
    s->files.SetDirectory(String(env, directory));
  } catch (...) {}
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nSendFile)(JNIEnv* env, jclass, jlong handle, jstring path, jbyteArray name) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->controller || s->stopping || !name) return false;
    const auto size = env->GetArrayLength(name);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    if (size <= 0 || size > UINT16_MAX) return false;
    std::string label(size, '\0');
    env->GetByteArrayRegion(name, 0, size, reinterpret_cast<jbyte*>(label.data()));
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    return s->files.Start(String(env, path), label);
  } catch (...) { return false; }
}
extern "C" JNIEXPORT void JNICALL JNI_METHOD(nFileBrowser)(
    JNIEnv* env, jclass, jlong handle, jbyteArray bytes, jboolean incoming, jboolean supported) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping) return;
    s->browser.SetSupported(supported);
    if (!bytes) { s->browser.Pause(); return; }
    const auto size = env->GetArrayLength(bytes);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return; }
    if (size < 0 || size > 1024 * 1024) return;
    std::string data(size, '\0');
    if (size) env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(data.data()));
    if (env->ExceptionCheck()) { env->ExceptionClear(); return; }
    if (incoming) s->browser.Handle(data);
    else s->browser.Command(data);
  } catch (...) {}
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nKeymapVault)(
    JNIEnv* env, jclass, jlong handle, jbyteArray bytes) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping || !bytes) return JNI_FALSE;
    const auto size = env->GetArrayLength(bytes);
    if (env->ExceptionCheck() || size <= 0 || size > 60000) return JNI_FALSE;
    std::string data(static_cast<size_t>(size), '\0');
    env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(data.data()));
    if (env->ExceptionCheck()) { env->ExceptionClear(); return JNI_FALSE; }
    if (data.empty()) return JNI_FALSE;
    // Shutdown() 在 peer_mutex 内置空 controller 后再销毁句柄；发送期间必须
    // 全程持锁，否则会在对端拆除时读到悬空指针。MiniRtcSendReliableDataFrame
    // 只做数据帧排队，不会回调进入 Shutdown 或重新获取 peer_mutex，故无死锁。
    std::lock_guard<std::mutex> lock(s->peer_mutex);
    if (s->stopping || !s->controller) return JNI_FALSE;
    return MiniRtcSendReliableDataFrame(s->controller, data.data(), data.size(), kControlStream) == 0 ? JNI_TRUE : JNI_FALSE;
  } catch (...) {
    return JNI_FALSE;
  }
}
extern "C" JNIEXPORT jint JNICALL JNI_METHOD(nPumpFiles)(JNIEnv*, jclass, jlong handle) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping) return 0;
    std::string heartbeat;
    bool keyboard_active = false;
    {
      std::lock_guard<std::mutex> keyboard_lock(s->keyboard_mutex);
      heartbeat = s->physical_keyboard.Heartbeat(s->game);
      keyboard_active = !s->pressed_keys.empty();
    }
    if (!heartbeat.empty()) s->Send(kKeyboardStream, heartbeat);
    s->browser.Tick();
    s->files.Pump();
    return s->files.Sending() ? 2 : (keyboard_active ? 1 : 0);
  } catch (...) { return 0; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nAnnouncementRequest)(
    JNIEnv* env, jclass, jlong handle, jbyteArray data) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->identity || s->stopping || !data) return false;
    const auto size = env->GetArrayLength(data);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    if (size <= 0 || size > 4096) return false;
    std::string bytes(size, '\0');
    env->GetByteArrayRegion(data, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    auto message = json::parse(bytes, nullptr, false);
    if (!message.is_object() || !message.contains("type") ||
        !message["type"].is_string() || message["type"] != "announcements_list") return false;
    return MiniRtcSendSignalMessage(s->identity, bytes.data(), bytes.size()) == 0;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT jstring JNICALL JNI_METHOD(nWake)(
    JNIEnv* env, jclass, jlong handle, jstring self, jstring command) {
  try {
    auto s = LookupSession(handle);
    // The single RTC executor owns LAN requests across signaling reconnects.
    // Only a live identity session can sign or receive a relay request.
    static mobile_controller::MobileWake local;
    if (s && s->stopping) s.reset();
    auto& wake = s ? s->wake : local;
    std::weak_ptr<Session> weak = s ? s->weak_from_this() : std::weak_ptr<Session>{};
    const auto result = wake.Run(String(env, command), String(env, self),
        s ? s->trust.get() : nullptr, [weak](const std::string& bytes) {
          try {
            if (auto locked = weak.lock(); locked && !locked->stopping && locked->identity) {
              return MiniRtcSendSignalMessage(locked->identity, bytes.data(), bytes.size()) == 0;
            }
            return false;
          } catch (...) { return false; }
        });
    return NewJavaStringFromUtf8(env, result);
  } catch (...) { return nullptr; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nPresenceRequest)(
    JNIEnv* env, jclass, jlong handle, jbyteArray data) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->identity || s->stopping || !data) return false;
    const auto size = env->GetArrayLength(data);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    if (size <= 0 || size > 4096) return false;
    std::string bytes(size, '\0');
    env->GetByteArrayRegion(data, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    auto message = json::parse(bytes, nullptr, false);
    if (!message.is_object() || !message.contains("type") || !message["type"].is_string() ||
        message["type"] != "recent_connections_presence" ||
        !message.contains("user_id") || !message["user_id"].is_string() ||
        !message.contains("devices") || !message["devices"].is_array() ||
        !message.contains("subscribe") || message["subscribe"] != true) return false;
    return MiniRtcSendSignalMessage(s->identity, bytes.data(), bytes.size()) == 0;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nClipboard)(
    JNIEnv* env, jclass, jlong handle, jbyteArray data) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->controller || s->stopping || !data) return false;
    const auto size = env->GetArrayLength(data);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    if (size <= 0 || size > static_cast<int>(kMaxClipboardBytes)) return false;
    std::string bytes(size, '\0');
    env->GetByteArrayRegion(data, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    if (bytes.find('\0') != std::string::npos) return false;
    const auto id = s->remote.find(':') == std::string::npos ? s->remote : s->direct.RemotePeerId();
    return !id.empty() && MiniRtcSendReliableDataFrameToPeer(
        s->controller, bytes.data(), bytes.size(), kClipboardStream, id.data(), id.size()) == 0;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT void JNICALL JNI_METHOD(nSurface)(JNIEnv* env, jclass, jlong handle, jobject surface) {
  try {
    auto s = LookupSession(handle);
    if (!s || s->stopping) return;
    s->Surface(env, surface);
  } catch (...) {}
}

extern "C" JNIEXPORT jboolean JNICALL JNI_METHOD(nRefreshWaitingVideo)(JNIEnv*, jclass, jlong handle) {
  try {
    auto s = LookupSession(handle);
    if (!s || !s->controller || s->stopping) return false;
    {
      std::lock_guard lock(s->render_mutex);
      // Width is published only after a frame reaches this surface. It is reset
      // on both surface replacement and monitor selection.
      if (!s->window || s->width != 0) return false;
    }
    const auto id = s->remote.find(':') == std::string::npos ? s->remote : s->direct.RemotePeerId();
    const auto stream = MakeDisplayStreamId(s->display.load());
    MiniRtcRequestRemoteVideoKeyFrame(s->controller, id.data(), id.size(), stream.c_str());
    return true;
  } catch (...) { return false; }
}
extern "C" JNIEXPORT void JNICALL JNI_METHOD(nVerifySignaling)(JNIEnv*, jclass, jlong handle, jboolean after_background) {
  try {
    auto session = LookupSession(handle);
    if (!session || session->stopping) return;
    const auto verify = after_background ? MiniRtcResumeSignal : MiniRtcVerifySignal;
    if (session->identity) verify(session->identity);
    if (session->controller && session->remote.find(':') == std::string::npos)
      verify(session->controller);
  } catch (...) {}
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(nDestroy)(JNIEnv*, jclass, jlong handle) {
  try {
    auto s = RemoveSession(handle);
    if (s) s->Shutdown();
  } catch (...) {}
}
