#include "keymap_sync/keymap_vault.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <exception>
#include <limits>
#include <string>
#include <utility>

#include "keymap_sync/floating_keymap.h"
#include "nlohmann/json.hpp"

namespace crossdesk::keymap_sync {
namespace {

using json = nlohmann::json;

// 无异常构建走显式失败返回，避免在禁用异常时生成不可编译的 try/catch。
#if (defined(_HAS_EXCEPTIONS) && _HAS_EXCEPTIONS == 0) || \
    (!defined(_HAS_EXCEPTIONS) && !defined(__cpp_exceptions) && !defined(__EXCEPTIONS) && \
     !defined(_CPPUNWIND))
#define KEYMAP_SYNC_TRY if (true)
#define KEYMAP_SYNC_CATCH(exception_type) else if (false)
#else
#define KEYMAP_SYNC_TRY try
#define KEYMAP_SYNC_CATCH(exception_type) catch (exception_type)
#endif

constexpr std::size_t kMaxKeyboardProfileBytes = 16U * 1024U;
constexpr std::size_t kMaxDataBytes = 56000;
constexpr std::size_t kMaxSnapshotBytes = 512U * 1024U;

bool IsContinuation(unsigned char value) {
  return (value & 0xc0U) == 0x80U;
}

bool DecodeUtf8(std::string_view value, std::size_t* offset, std::uint32_t* codepoint) {
  if (*offset >= value.size()) return false;
  const unsigned char first = static_cast<unsigned char>(value[*offset]);
  if (first <= 0x7fU) {
    *codepoint = first;
    ++(*offset);
    return true;
  }
  std::size_t length = 0;
  std::uint32_t result = 0;
  std::uint32_t minimum = 0;
  if (first >= 0xc2U && first <= 0xdfU) {
    length = 2;
    result = first & 0x1fU;
    minimum = 0x80U;
  } else if (first >= 0xe0U && first <= 0xefU) {
    length = 3;
    result = first & 0x0fU;
    minimum = 0x800U;
  } else if (first >= 0xf0U && first <= 0xf4U) {
    length = 4;
    result = first & 0x07U;
    minimum = 0x10000U;
  } else {
    return false;
  }
  if (*offset + length > value.size()) return false;
  for (std::size_t i = 1; i < length; ++i) {
    const unsigned char part = static_cast<unsigned char>(value[*offset + i]);
    if (!IsContinuation(part)) return false;
    result = (result << 6U) | (part & 0x3fU);
  }
  if (result < minimum || result > 0x10ffffU || (result >= 0xd800U && result <= 0xdfffU)) {
    return false;
  }
  *codepoint = result;
  *offset += length;
  return true;
}

bool IsValidUtf8(std::string_view value, std::size_t* codepoint_count = nullptr) {
  std::size_t offset = 0;
  std::size_t count = 0;
  while (offset < value.size()) {
    std::uint32_t codepoint = 0;
    if (!DecodeUtf8(value, &offset, &codepoint)) return false;
    ++count;
  }
  if (codepoint_count != nullptr) *codepoint_count = count;
  return true;
}

bool HasForbiddenKeyboardControl(std::string_view value) {
  for (std::size_t offset = 0; offset < value.size();) {
    std::uint32_t codepoint = 0;
    if (!DecodeUtf8(value, &offset, &codepoint)) return true;
    if ((codepoint < 0x20U && codepoint != '\n' && codepoint != '\r') ||
        (codepoint >= 0x80U && codepoint <= 0x9fU)) {
      return true;
    }
    if (codepoint == 0x7fU) return true;
  }
  return false;
}

bool HasValidKeyboardLines(std::string_view value) {
  std::size_t line_start = 0;
  std::size_t line_count = 1;
  for (std::size_t i = 0; i < value.size(); ++i) {
    if (value[i] == '\r') {
      if (i + 1 >= value.size() || value[i + 1] != '\n') return false;
    }
    if (value[i] != '\n') continue;
    std::size_t line_end = i;
    if (line_end > line_start && value[line_end - 1] == '\r') --line_end;
    if (line_end - line_start > 512) return false;
    ++line_count;
    if (line_count > 200) return false;
    line_start = i + 1;
  }
  return value.size() - line_start <= 512;
}

bool IsValidSourcePlatform(const std::string& value) {
  if (value.empty()) return true;
  std::size_t codepoints = 0;
  if (!IsValidUtf8(value, &codepoints) || codepoints > 32) return false;
  for (std::size_t offset = 0; offset < value.size();) {
    std::uint32_t codepoint = 0;
    if (!DecodeUtf8(value, &offset, &codepoint)) return false;
    if (codepoint < 0x20U || codepoint == 0x7fU) return false;
  }
  return true;
}

bool IsInteger(const json& value) {
  return value.is_number_integer() || value.is_number_unsigned();
}

bool ReadUInt32(const json& object, const char* key, std::uint32_t* result) {
  const auto it = object.find(key);
  if (it == object.end() || !IsInteger(*it)) return false;
  KEYMAP_SYNC_TRY {
    if (it->is_number_unsigned()) {
      const std::uint64_t value = it->get<std::uint64_t>();
      if (value > std::numeric_limits<std::uint32_t>::max()) return false;
      *result = static_cast<std::uint32_t>(value);
      return true;
    }
    const std::int64_t value = it->get<std::int64_t>();
    if (value < 0 || static_cast<std::uint64_t>(value) > std::numeric_limits<std::uint32_t>::max()) {
      return false;
    }
    *result = static_cast<std::uint32_t>(value);
    return true;
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return false;
  }
}

bool ReadInt64(const json& object, const char* key, std::int64_t* result, bool required) {
  const auto it = object.find(key);
  if (it == object.end()) return !required;
  if (!IsInteger(*it)) return false;
  KEYMAP_SYNC_TRY {
    if (it->is_number_unsigned()) {
      const std::uint64_t value = it->get<std::uint64_t>();
      if (value > static_cast<std::uint64_t>(std::numeric_limits<std::int64_t>::max())) return false;
      *result = static_cast<std::int64_t>(value);
    } else {
      *result = it->get<std::int64_t>();
    }
    return true;
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return false;
  }
}

bool IsVaultEnvelope(const json& root) {
  if (!root.is_object()) return false;
  const auto type = root.find("type");
  const auto version = root.find("version");
  if (type == root.end() || !type->is_string() || type->get<std::string>() != "keymap_vault") {
    return false;
  }
  if (version == root.end() || !IsInteger(*version)) return false;
  if (version->is_number_unsigned()) return version->get<std::uint64_t>() == 1;
  return version->get<std::int64_t>() == 1;
}

struct DataPatch {
  bool hasKeyboardWindows = false;
  bool hasKeyboardMacos = false;
  bool hasFloatingKeymap = false;
  bool hasSourcePlatform = false;
  VaultData value;
};

bool CanonicalizeFloating(const json& value, std::string* output) {
  std::string text;
  KEYMAP_SYNC_TRY {
    if (value.is_string()) {
      text = value.get<std::string>();
    } else if (value.is_object()) {
      text = value.dump(-1, ' ', false, json::error_handler_t::replace);
    } else {
      return false;
    }
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return false;
  }
  bool ok = false;
  const FloatingKeymap parsed = ParseFloatingKeymap(text, &ok);
  if (!ok) return false;
  const std::string canonical = SerializeFloatingKeymap(parsed);
  if (canonical.empty()) return false;
  *output = canonical;
  return true;
}

bool ParseDataObject(const json& object, bool require_field, DataPatch* patch) {
  if (!object.is_object()) return false;
  bool has_field = false;

  const auto windows = object.find("keyboard_windows");
  if (windows != object.end()) {
    if (!windows->is_string()) return false;
    patch->hasKeyboardWindows = true;
    patch->value.keyboardWindows = windows->get<std::string>();
    if (!IsValidKeyboardProfileString(patch->value.keyboardWindows)) return false;
    has_field = true;
  }

  const auto macos = object.find("keyboard_macos");
  if (macos != object.end()) {
    if (!macos->is_string()) return false;
    patch->hasKeyboardMacos = true;
    patch->value.keyboardMacos = macos->get<std::string>();
    if (!IsValidKeyboardProfileString(patch->value.keyboardMacos)) return false;
    has_field = true;
  }

  const auto floating = object.find("floating_keymap");
  if (floating != object.end()) {
    patch->hasFloatingKeymap = true;
    if (!CanonicalizeFloating(*floating, &patch->value.floatingKeymapJson)) return false;
    has_field = true;
  }

  const auto source = object.find("source_platform");
  if (source != object.end()) {
    if (!source->is_string()) return false;
    patch->hasSourcePlatform = true;
    patch->value.sourcePlatform = source->get<std::string>();
    if (!IsValidSourcePlatform(patch->value.sourcePlatform)) return false;
    has_field = true;
  }

  return !require_field || has_field;
}

json DataToJson(const VaultData& data) {
  json object = json::object();
  if (!data.keyboardWindows.empty()) object["keyboard_windows"] = data.keyboardWindows;
  if (!data.keyboardMacos.empty()) object["keyboard_macos"] = data.keyboardMacos;
  if (!data.floatingKeymapJson.empty()) object["floating_keymap"] = data.floatingKeymapJson;
  if (!data.sourcePlatform.empty()) object["source_platform"] = data.sourcePlatform;
  return object;
}

bool DataFitsFrame(const VaultData& data) {
  KEYMAP_SYNC_TRY {
    return DataToJson(data).dump(-1, ' ', false, json::error_handler_t::replace).size() <= kMaxDataBytes;
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return false;
  }
}

std::string DumpFrame(const json& envelope, std::size_t data_bytes = 0) {
  KEYMAP_SYNC_TRY {
    const std::string output = envelope.dump(-1, ' ', false, json::error_handler_t::replace);
    if (data_bytes > kMaxDataBytes || output.size() > kMaxFrameBytes) return {};
    return output;
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return {};
  }
}

std::string BuildReply(std::uint32_t request_id, bool ok, const std::string& error,
                       const VaultData& data, bool stale) {
  json envelope = json::object();
  envelope["type"] = "keymap_vault";
  envelope["version"] = 1;
  envelope["op"] = "reply";
  envelope["request_id"] = request_id;
  envelope["ok"] = ok;
  if (!ok) {
    envelope["error"] = error;
    return DumpFrame(envelope);
  }
  envelope["updated_at"] = data.updatedAt;
  if (stale) envelope["stale"] = true;
  const json data_json = DataToJson(data);
  envelope["data"] = data_json;
  std::size_t data_bytes = 0;
  KEYMAP_SYNC_TRY {
    data_bytes = data_json.dump(-1, ' ', false, json::error_handler_t::replace).size();
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return {};
  }
  return DumpFrame(envelope, data_bytes);
}

bool SameData(const VaultData& left, const VaultData& right) {
  return left.keyboardWindows == right.keyboardWindows &&
         left.keyboardMacos == right.keyboardMacos &&
         left.floatingKeymapJson == right.floatingKeymapJson &&
         left.sourcePlatform == right.sourcePlatform && left.updatedAt == right.updatedAt;
}

bool CanonicalizeClientData(const VaultData& input, VaultData* output) {
  *output = VaultData{};
  bool has_field = false;
  if (!input.keyboardWindows.empty()) {
    if (!IsValidKeyboardProfileString(input.keyboardWindows)) return false;
    output->keyboardWindows = input.keyboardWindows;
    has_field = true;
  }
  if (!input.keyboardMacos.empty()) {
    if (!IsValidKeyboardProfileString(input.keyboardMacos)) return false;
    output->keyboardMacos = input.keyboardMacos;
    has_field = true;
  }
  if (!input.floatingKeymapJson.empty()) {
    KEYMAP_SYNC_TRY {
      const json floating = json::parse(input.floatingKeymapJson, nullptr, false);
      if (floating.is_discarded()) return false;
      if (!CanonicalizeFloating(floating, &output->floatingKeymapJson)) return false;
    } KEYMAP_SYNC_CATCH(const std::exception&) {
      return false;
    }
    has_field = true;
  }
  if (!input.sourcePlatform.empty()) {
    if (!IsValidSourcePlatform(input.sourcePlatform)) return false;
    output->sourcePlatform = input.sourcePlatform;
    has_field = true;
  }
  return has_field;
}

}  // namespace

bool IsValidKeyboardProfileString(const std::string& value) {
  if (value.size() > kMaxKeyboardProfileBytes || value.find('\0') != std::string::npos) {
    return false;
  }
  if (value.empty()) return true;
  if (!IsValidUtf8(value) || HasForbiddenKeyboardControl(value) || !HasValidKeyboardLines(value)) {
    return false;
  }
  // KeyboardProfile::Encode 在无 swap 预设时首行就是 "Ctrl+X=Y" 映射行，因此每一非空行
  // 只要求以 '@' 开头或包含 '='，与 KeyboardProfile::Decode 语义保持一致。
  std::size_t pos = 0;
  while (pos < value.size()) {
    auto nl = value.find('\n', pos);
    std::string_view line(value.data() + pos, (nl == std::string::npos ? value.size() : nl) - pos);
    while (!line.empty() && line.back() == '\r') line.remove_suffix(1);
    if (!line.empty() && line.front() != '@' && line.find('=') == std::string_view::npos) return false;
    if (nl == std::string::npos) break;
    pos = nl + 1;
  }
  return true;
}

bool VaultData::empty() const {
  return keyboardWindows.empty() && keyboardMacos.empty() && floatingKeymapJson.empty() &&
         sourcePlatform.empty();
}

std::string KeymapVaultClient::BuildGetRequest(std::uint32_t requestId) {
  KEYMAP_SYNC_TRY {
    json envelope = json::object();
    envelope["type"] = "keymap_vault";
    envelope["version"] = 1;
    envelope["op"] = "get";
    envelope["request_id"] = requestId;
    return DumpFrame(envelope);
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return {};
  }
}

std::string KeymapVaultClient::BuildPutRequest(std::uint32_t requestId, std::int64_t updatedAtMs,
                                               const VaultData& data) {
  KEYMAP_SYNC_TRY {
    VaultData canonical;
    if (!CanonicalizeClientData(data, &canonical) || !DataFitsFrame(canonical)) return {};
    const json data_json = DataToJson(canonical);
    json envelope = json::object();
    envelope["type"] = "keymap_vault";
    envelope["version"] = 1;
    envelope["op"] = "put";
    envelope["request_id"] = requestId;
    envelope["updated_at"] = updatedAtMs;
    envelope["data"] = data_json;
    return DumpFrame(envelope, data_json.dump(-1, ' ', false, json::error_handler_t::replace).size());
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return {};
  }
}

bool KeymapVaultClient::MayHandle(std::string_view bytes) {
  if (bytes.size() > kMaxFrameBytes || bytes.find("keymap_vault") == std::string_view::npos) {
    return false;
  }
  KEYMAP_SYNC_TRY {
    const json root = json::parse(bytes, nullptr, false);
    return !root.is_discarded() && IsVaultEnvelope(root);
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return false;
  }
}

KeymapVaultClient::IncomingEvent KeymapVaultClient::ParseIncoming(std::string_view bytes) {
  IncomingEvent event;
  if (!MayHandle(bytes)) return event;
  KEYMAP_SYNC_TRY {
    const json root = json::parse(bytes, nullptr, false);
    const auto op = root.find("op");
    if (op == root.end() || !op->is_string()) return event;
    event.op = op->get<std::string>();
    if (event.op != "reply" && event.op != "put" && event.op != "get") return IncomingEvent{};
    if (!ReadUInt32(root, "request_id", &event.requestId)) return IncomingEvent{};

    if (event.op == "reply") {
      const auto ok = root.find("ok");
      if (ok == root.end() || !ok->is_boolean()) return IncomingEvent{};
      event.ok = ok->get<bool>();
      if (!ReadInt64(root, "updated_at", &event.updatedAt, false)) return IncomingEvent{};
      const auto stale = root.find("stale");
      if (stale != root.end()) {
        if (!stale->is_boolean()) return IncomingEvent{};
        event.stale = stale->get<bool>();
      }
      if (!event.ok) {
        const auto error = root.find("error");
        if (error == root.end() || !error->is_string()) return IncomingEvent{};
        event.error = error->get<std::string>();
      } else {
        const auto data = root.find("data");
        if (data == root.end()) return IncomingEvent{};
        DataPatch patch;
        if (!ParseDataObject(*data, false, &patch)) return IncomingEvent{};
        event.data = patch.value;
        event.data.updatedAt = event.updatedAt;
      }
    } else if (event.op == "put") {
      if (!ReadInt64(root, "updated_at", &event.updatedAt, true)) return IncomingEvent{};
      const auto data = root.find("data");
      if (data == root.end()) return IncomingEvent{};
      DataPatch patch;
      if (!ParseDataObject(*data, true, &patch)) return IncomingEvent{};
      event.data = patch.value;
      event.data.updatedAt = event.updatedAt;
      event.ok = true;
    } else {
      event.ok = true;
    }
    event.valid = true;
    return event;
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return IncomingEvent{};
  }
}

std::string KeymapVaultStore::HandleHostMessage(std::string_view bytes, std::int64_t now_ms,
                                                bool* handled, bool* changed) {
  if (handled != nullptr) *handled = false;
  if (changed != nullptr) *changed = false;
  if (!KeymapVaultClient::MayHandle(bytes)) return {};

  KEYMAP_SYNC_TRY {
    const json root = json::parse(bytes, nullptr, false);
    const auto op = root.find("op");
    if (op == root.end() || !op->is_string()) return {};
    const std::string operation = op->get<std::string>();
    if (operation != "get" && operation != "put") return {};
    if (handled != nullptr) *handled = true;

    std::uint32_t request_id = 0;
    if (!ReadUInt32(root, "request_id", &request_id)) {
      return BuildReply(request_id, false, "invalid_request", data_, false);
    }
    if (operation == "get") return BuildReply(request_id, true, {}, data_, false);

    std::int64_t incoming_updated_at = 0;
    const auto updated_at = root.find("updated_at");
    if (updated_at == root.end() || !ReadInt64(root, "updated_at", &incoming_updated_at, true)) {
      return BuildReply(request_id, false, "invalid_request", data_, false);
    }
    const auto data = root.find("data");
    DataPatch patch;
    if (data == root.end() || !ParseDataObject(*data, true, &patch)) {
      return BuildReply(request_id, false, "invalid_data", data_, false);
    }

    if (incoming_updated_at > 0 && data_.updatedAt > incoming_updated_at) {
      return BuildReply(request_id, true, {}, data_, true);
    }

    VaultData candidate = data_;
    if (patch.hasKeyboardWindows) candidate.keyboardWindows = patch.value.keyboardWindows;
    if (patch.hasKeyboardMacos) candidate.keyboardMacos = patch.value.keyboardMacos;
    if (patch.hasFloatingKeymap) candidate.floatingKeymapJson = patch.value.floatingKeymapJson;
    if (patch.hasSourcePlatform) candidate.sourcePlatform = patch.value.sourcePlatform;
    candidate.updatedAt = incoming_updated_at > 0 ? incoming_updated_at : now_ms;

    if (!DataFitsFrame(candidate)) {
      return BuildReply(request_id, false, "too_large", data_, false);
    }
    const bool state_changed = !SameData(data_, candidate);
    if (state_changed) data_ = std::move(candidate);
    if (changed != nullptr) *changed = state_changed;
    return BuildReply(request_id, true, {}, data_, false);
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    if (handled != nullptr) *handled = true;
    return {};
  }
}

bool KeymapVaultStore::RestoreFromFileContent(std::string_view file_content) {
  if (file_content.size() > kMaxSnapshotBytes) return false;
  KEYMAP_SYNC_TRY {
    const json root = json::parse(file_content, nullptr, false);
    if (root.is_discarded() || !root.is_object()) return false;
    const auto version = root.find("version");
    if (version == root.end() || !IsInteger(*version) ||
        (version->is_number_unsigned() ? version->get<std::uint64_t>() != 1
                                       : version->get<std::int64_t>() != 1)) {
      return false;
    }
    std::int64_t updated_at = 0;
    if (!ReadInt64(root, "updated_at", &updated_at, true)) return false;
    const auto data = root.find("data");
    if (data == root.end()) return false;
    DataPatch patch;
    if (!ParseDataObject(*data, false, &patch)) return false;
    VaultData restored = patch.value;
    restored.updatedAt = updated_at;
    if (!DataFitsFrame(restored)) return false;
    data_ = std::move(restored);
    return true;
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return false;
  }
}

std::string KeymapVaultStore::ExportFileContent() const {
  KEYMAP_SYNC_TRY {
    json root = json::object();
    root["version"] = 1;
    root["updated_at"] = data_.updatedAt;
    root["data"] = DataToJson(data_);
    return root.dump(-1, ' ', false, json::error_handler_t::replace);
  } KEYMAP_SYNC_CATCH(const std::exception&) {
    return {};
  }
}

}  // namespace crossdesk::keymap_sync
