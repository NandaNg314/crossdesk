/*
 * @Author: DI JUNKUN
 * @Date: 2026-10-26
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#ifndef _WINDOWS_TEXT_INPUT_H_
#define _WINDOWS_TEXT_INPUT_H_

#include <Windows.h>

#include <algorithm>
#include <cstring>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "remote_action.h"
#include "windows_input_marker.h"

namespace crossdesk {

inline bool DecodeUtf8ToWideText(const std::string& text,
                                 std::wstring& characters) {
  characters.clear();
  if (text.empty() || text.size() > kMaxTextInputBytes ||
      text.find('\0') != std::string::npos) return false;
  const int bytes = static_cast<int>(text.size());
  const int length = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS,
                                         text.data(), bytes, nullptr, 0);
  if (length == 0) return false;
  characters.assign(length, L'\0');
  return MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, text.data(), bytes,
                             characters.data(), length) == length;
}

inline bool IsWindowsImeSwallowedPunctuation(wchar_t ch) {
  // Chinese / CJK & fullwidth punctuation blocks that Chinese TSF IMEs (WeType,
  // Microsoft Pinyin) and Chromium/Electron frequently swallow when injected as
  // synthetic VK_PACKET (KEYEVENTF_UNICODE) keystrokes.
  if (ch >= 0x3000 && ch <= 0x303F) return true;  // 。 、 《 》 【 】 「 」 etc.
  if (ch >= 0xFF00 && ch <= 0xFFEF) return true;  // ， ？ ！ ： ； （ ） ～ ￥ etc.
  if (ch >= 0x2010 && ch <= 0x2027) return true;  // — “ ” ‘ ’ … · etc.
  if (ch >= 0x2030 && ch <= 0x205E) return true;  // ‹ › ‼ ‽ etc.
  if (ch >= 0xFE10 && ch <= 0xFE6F) return true;  // Vertical & CJK compat punctuation.
  if (ch == 0x00B7) return true;                  // Middle dot (·).
  return false;
}

inline bool NeedsWindowsClipboardPunctuationBypass(const std::string& text) {
  std::wstring characters;
  if (!DecodeUtf8ToWideText(text, characters)) return false;
  for (wchar_t ch : characters) {
    if (IsWindowsImeSwallowedPunctuation(ch)) return true;
  }
  return false;
}

inline bool ShouldUseWindowsClipboardTextInjection(const std::string& text) {
  std::wstring characters;
  if (!DecodeUtf8ToWideText(text, characters)) return false;
  bool has_non_control = false;
  for (wchar_t ch : characters) {
    if (ch != L'\r' && ch != L'\n' && ch != L'\t') {
      has_non_control = true;
      break;
    }
  }
  return has_non_control;
}

inline bool IsWindowsCtrlShiftVTerminalWindow() {
  const HWND fg = GetForegroundWindow();
  if (!fg) return false;
  wchar_t cls[128]{};
  const int len =
      GetClassNameW(fg, cls, static_cast<int>(sizeof(cls) / sizeof(cls[0])));
  if (len <= 0) return false;
  return _wcsicmp(cls, L"CASCADIA_HOSTING_WINDOW_CLASS") == 0 ||
         _wcsicmp(cls, L"org.wezfurlong.wezterm") == 0 ||
         _wcsicmp(cls, L"mintty") == 0;
}

inline bool IsWindowsLegacyConsoleWindow() {
  const HWND fg = GetForegroundWindow();
  if (!fg) return false;
  wchar_t cls[128]{};
  const int len =
      GetClassNameW(fg, cls, static_cast<int>(sizeof(cls) / sizeof(cls[0])));
  if (len <= 0) return false;
  return _wcsicmp(cls, L"ConsoleWindowClass") == 0 ||
         _wcsicmp(cls, L"PuTTY") == 0 ||
         _wcsicmp(cls, L"VirtualConsoleClass") == 0;
}

inline bool IsWindowsTerminalForegroundWindow() {
  return IsWindowsCtrlShiftVTerminalWindow() || IsWindowsLegacyConsoleWindow();
}

inline bool BuildWindowsTextInputs(const std::string& text,
                                   std::vector<INPUT>& inputs) {
  inputs.clear();
  std::wstring characters;
  if (!DecodeUtf8ToWideText(text, characters)) return false;

  inputs.reserve(characters.size() * 2);
  for (size_t index = 0; index < characters.size(); ++index) {
    const wchar_t character = characters[index];
    INPUT input{};
    input.type = INPUT_KEYBOARD;
    input.ki.dwExtraInfo = static_cast<ULONG_PTR>(kInjectedKeyboardInputMarker);
    if (character == L'\r' || character == L'\n' || character == L'\t') {
      input.ki.wVk = character == L'\t' ? VK_TAB : VK_RETURN;
      if (character == L'\r' && index + 1 < characters.size() &&
          characters[index + 1] == L'\n') ++index;
    } else {
      input.ki.wScan = static_cast<WORD>(character);
      input.ki.dwFlags = KEYEVENTF_UNICODE;
    }
    inputs.push_back(input);
    input.ki.dwFlags |= KEYEVENTF_KEYUP;
    inputs.push_back(input);
  }
  return true;
}

inline void AppendWideCharUnicodeInputs(wchar_t character,
                                        std::vector<INPUT>& inputs) {
  INPUT input{};
  input.type = INPUT_KEYBOARD;
  input.ki.dwExtraInfo = static_cast<ULONG_PTR>(kInjectedKeyboardInputMarker);
  input.ki.wScan = static_cast<WORD>(character);
  input.ki.dwFlags = KEYEVENTF_UNICODE;
  inputs.push_back(input);
  input.ki.dwFlags |= KEYEVENTF_KEYUP;
  inputs.push_back(input);
}

inline bool BuildWindowsSecureDesktopTextInputs(std::string_view utf8_text,
                                                std::vector<INPUT>& inputs,
                                                bool caps_lock_on) {
  inputs.clear();
  std::wstring characters;
  if (!DecodeUtf8ToWideText(std::string(utf8_text), characters)) return false;

  const auto append_key = [&](WORD vk, WORD scan, bool extended, bool key_up) {
    INPUT input{};
    input.type = INPUT_KEYBOARD;
    input.ki.wVk = vk;
    input.ki.wScan = scan;
    input.ki.dwFlags = static_cast<DWORD>(key_up ? KEYEVENTF_KEYUP : 0) |
                       static_cast<DWORD>(extended ? KEYEVENTF_EXTENDEDKEY : 0);
    input.ki.dwExtraInfo =
        static_cast<ULONG_PTR>(kInjectedKeyboardInputMarker);
    inputs.push_back(input);
  };

  const WORD shift_scan =
      static_cast<WORD>(MapVirtualKeyW(VK_LSHIFT, MAPVK_VK_TO_VSC));
  for (size_t index = 0; index < characters.size(); ++index) {
    const wchar_t character = characters[index];
    if (character == L'\r' || character == L'\n' || character == L'\t') {
      const WORD vk = character == L'\t' ? VK_TAB : VK_RETURN;
      if (character == L'\r' && index + 1 < characters.size() &&
          characters[index + 1] == L'\n') {
        ++index;
      }
      const WORD scan =
          static_cast<WORD>(MapVirtualKeyW(vk, MAPVK_VK_TO_VSC));
      if (scan == 0) {
        AppendWideCharUnicodeInputs(character, inputs);
        continue;
      }
      append_key(vk, scan, false, false);
      append_key(vk, scan, false, true);
      continue;
    }
    if (character < 0x20 || character > 0x7E) {
      AppendWideCharUnicodeInputs(character, inputs);
      continue;
    }
    const SHORT result = VkKeyScanW(character);
    if (result == -1) {
      AppendWideCharUnicodeInputs(character, inputs);
      continue;
    }
    const WORD vk = static_cast<WORD>(result & 0xFF);
    const BYTE shift_state = static_cast<BYTE>((result >> 8) & 0xFF);
    const WORD scan = static_cast<WORD>(MapVirtualKeyW(vk, MAPVK_VK_TO_VSC));
    if ((shift_state & ~0x1) != 0 || vk == 0 || scan == 0) {
      AppendWideCharUnicodeInputs(character, inputs);
      continue;
    }
    const UINT ex_scan = MapVirtualKeyW(vk, MAPVK_VK_TO_VSC_EX);
    const bool extended = ((ex_scan >> 8) & 0xFF) == 0xE0 ||
                          ((ex_scan >> 8) & 0xFF) == 0xE1;
    const bool need_shift = (shift_state & 0x1) != 0;
    const bool is_letter =
        (character >= L'a' && character <= L'z') ||
        (character >= L'A' && character <= L'Z');
    // Caps Lock flips letter case, so compensate when the host lock state
    // conflicts with the requested letter case.
    const bool press_shift =
        is_letter ? (need_shift != caps_lock_on) : need_shift;
    if (press_shift && shift_scan == 0) {
      AppendWideCharUnicodeInputs(character, inputs);
      continue;
    }
    if (press_shift) {
      append_key(VK_LSHIFT, shift_scan, false, false);
    }
    append_key(vk, scan, extended, false);
    append_key(vk, scan, extended, true);
    if (press_shift) {
      append_key(VK_LSHIFT, shift_scan, false, true);
    }
  }
  return true;
}

inline bool BuildWindowsSecureDesktopTextInputs(std::string_view utf8_text,
                                                std::vector<INPUT>& inputs) {
  const bool caps_lock_on = (GetKeyState(VK_CAPITAL) & 1) != 0;
  return BuildWindowsSecureDesktopTextInputs(utf8_text, inputs, caps_lock_on);
}

// A partial batch must never be replayed. Release its final key if necessary,
// retaining the original count and error for the desktop-routing decision.
template <typename Sender>
UINT SendWindowsTextInputs(std::vector<INPUT>& inputs, Sender send) {
  const UINT count = static_cast<UINT>(inputs.size());
  SetLastError(ERROR_SUCCESS);
  const UINT sent = send(inputs.data(), count);
  if (sent == count) return sent;
  const DWORD error = GetLastError();
  if (sent < count && sent % 2 != 0) send(&inputs[sent], 1);
  SetLastError(error != ERROR_SUCCESS ? error : ERROR_GEN_FAILURE);
  return sent;
}

namespace windows_text_detail {

struct SavedClipboardFormat {
  UINT format = 0;
  std::vector<unsigned char> bytes;
};

inline bool OpenClipboardWithRetry() {
  for (int attempt = 0; attempt < 10; ++attempt) {
    if (OpenClipboard(nullptr)) return true;
    Sleep(10);
  }
  return false;
}

inline std::wstring NormalizeLineEndingsToCrlf(const std::wstring& src) {
  std::wstring out;
  out.reserve(src.size() + 16);
  for (size_t i = 0; i < src.size(); ++i) {
    const wchar_t ch = src[i];
    if (ch == L'\r') {
      if (i + 1 < src.size() && src[i + 1] == L'\n') ++i;
      out.push_back(L'\r');
      out.push_back(L'\n');
    } else if (ch == L'\n') {
      out.push_back(L'\r');
      out.push_back(L'\n');
    } else {
      out.push_back(ch);
    }
  }
  return out;
}

inline bool SetClipboardDwordFormat(UINT format, DWORD value) {
  if (format == 0) return false;
  HGLOBAL mem = GlobalAlloc(GMEM_MOVEABLE, sizeof(DWORD));
  if (!mem) return false;
  auto* dst = static_cast<DWORD*>(GlobalLock(mem));
  if (!dst) {
    GlobalFree(mem);
    return false;
  }
  *dst = value;
  GlobalUnlock(mem);
  if (!SetClipboardData(format, mem)) {
    GlobalFree(mem);
    return false;
  }
  return true;
}

inline void MarkClipboardTransientSilent() {
  static const UINT kExcludeMonitor =
      RegisterClipboardFormatW(L"ExcludeClipboardContentFromMonitorProcessing");
  static const UINT kIncludeHistory =
      RegisterClipboardFormatW(L"CanIncludeInClipboardHistory");
  static const UINT kUploadCloud =
      RegisterClipboardFormatW(L"CanUploadClipboardContentToCloud");
  SetClipboardDwordFormat(kExcludeMonitor, 0);
  SetClipboardDwordFormat(kIncludeHistory, 0);
  SetClipboardDwordFormat(kUploadCloud, 0);
}

inline bool IsSafeBackupClipboardFormat(UINT format) {
  switch (format) {
    case CF_UNICODETEXT:
    case CF_TEXT:
    case CF_OEMTEXT:
    case CF_LOCALE:
    case CF_HDROP:
    case CF_DIB:
    case CF_DIBV5:
      return true;
    default:
      break;
  }
  static const UINT kHtml = RegisterClipboardFormatW(L"HTML Format");
  static const UINT kRtf = RegisterClipboardFormatW(L"Rich Text Format");
  static const UINT kDropEffect =
      RegisterClipboardFormatW(L"Preferred DropEffect");
  static const UINT kPng = RegisterClipboardFormatW(L"PNG");
  return format == kHtml || format == kRtf || format == kDropEffect ||
         format == kPng;
}

inline bool SnapshotClipboardLocked(std::vector<SavedClipboardFormat>& backup,
                                    bool& had_any_format) {
  backup.clear();
  had_any_format = false;
  constexpr size_t kMaxBackupTotalBytes = 64u * 1024u * 1024u;
  size_t total_bytes = 0;

  // Windows automatically synthesizes CF_TEXT/CF_OEMTEXT from CF_UNICODETEXT
  // and CF_DIB/CF_BITMAP from CF_DIBV5; skip redundant aliases to cut copy cost.
  const bool has_unicode_text = IsClipboardFormatAvailable(CF_UNICODETEXT) != FALSE;
  const bool has_dibv5 = IsClipboardFormatAvailable(CF_DIBV5) != FALSE;

  for (UINT fmt = EnumClipboardFormats(0); fmt != 0;
       fmt = EnumClipboardFormats(fmt)) {
    had_any_format = true;
    // Skip aliases Windows synthesizes before the backup-format check so
    // auxiliary metadata formats do not disable the safe empty bypass.
    if (has_unicode_text && (fmt == CF_TEXT || fmt == CF_OEMTEXT)) continue;
    if (has_dibv5 && (fmt == CF_DIB || fmt == CF_BITMAP || fmt == CF_PALETTE)) continue;
    if (!IsSafeBackupClipboardFormat(fmt)) continue;
    HANDLE handle = GetClipboardData(fmt);
    if (!handle) return false;
    const SIZE_T size = GlobalSize(handle);
    if (size == 0 || size > kMaxBackupTotalBytes ||
        total_bytes + size > kMaxBackupTotalBytes) {
      // Never clobber an oversized image/payload the user copied.
      return false;
    }
    const void* src = GlobalLock(handle);
    if (!src) return false;
    SavedClipboardFormat entry;
    entry.format = fmt;
    entry.bytes.resize(size);
    std::memcpy(entry.bytes.data(), src, size);
    GlobalUnlock(handle);
    total_bytes += size;
    backup.push_back(std::move(entry));
  }
  // Refuse to empty the clipboard when it held only non-backupable objects.
  if (had_any_format && backup.empty()) return false;
  return true;
}

inline void RestoreClipboardLocked(
    const std::vector<SavedClipboardFormat>& backup) {
  if (!EmptyClipboard()) return;
  for (const auto& entry : backup) {
    if (entry.bytes.empty()) continue;
    HGLOBAL mem = GlobalAlloc(GMEM_MOVEABLE, entry.bytes.size());
    if (!mem) continue;
    void* dst = GlobalLock(mem);
    if (!dst) {
      GlobalFree(mem);
      continue;
    }
    std::memcpy(dst, entry.bytes.data(), entry.bytes.size());
    GlobalUnlock(mem);
    if (!SetClipboardData(entry.format, mem)) {
      GlobalFree(mem);
    }
  }
  // Keep restore out of Win+V history and CrossDesk's own clipboard sync monitor.
  MarkClipboardTransientSilent();
}

}  // namespace windows_text_detail

// Host-local synchronous clipboard paste for all non-control text on the
// ordinary user desktop (plain ASCII included), bypassing Chinese TSF IMEs
// (WeType, Microsoft Pinyin) that hijack synthetic VK_PACKET / KEYEVENTF_UNICODE
// keystrokes and emit Atbash-style garbage (e.g. "https://..." -> "刚刚开会：、、...").
// Because clipboard write and paste happen atomically on the host itself (never
// across separate network channels), stale clipboard contents can never be
// pasted; if clipboard access fails, returns false so the caller seamlessly
// falls back to KEYEVENTF_UNICODE.
template <typename Sender>
bool TryInjectWindowsTextViaClipboard(const std::string& text, Sender send) {
  // Never synthesize a paste chord while the user physically holds a modifier;
  // otherwise the injected V/Ctrl events mix with the physical chord and our
  // synthetic key-up could release a key the user is still holding.
  if ((GetAsyncKeyState(VK_CONTROL) & 0x8000) ||
      (GetAsyncKeyState(VK_SHIFT) & 0x8000) ||
      (GetAsyncKeyState(VK_MENU) & 0x8000) ||
      (GetAsyncKeyState(VK_LWIN) & 0x8000) ||
      (GetAsyncKeyState(VK_RWIN) & 0x8000)) {
    return false;
  }
  if (IsWindowsLegacyConsoleWindow()) return false;
  const bool ctrl_shift_v_terminal = IsWindowsCtrlShiftVTerminalWindow();
  std::wstring characters;
  if (!DecodeUtf8ToWideText(text, characters)) return false;
  // 非终端窗口将裸 LF/CR 规范化为 CRLF，避免部分 Windows Edit/聊天控件截断或丢换行；
  // 终端窗口（Ctrl+Shift+V）保留原始行尾，防止 PTY/Vim 将 \r\n 误解析为双换行。
  const std::wstring clipboard_text =
      ctrl_shift_v_terminal
          ? characters
          : windows_text_detail::NormalizeLineEndingsToCrlf(characters);

  std::vector<windows_text_detail::SavedClipboardFormat> backup;
  bool had_any_format = false;
  DWORD written_seq = 0;

  if (!windows_text_detail::OpenClipboardWithRetry()) return false;
  if (!windows_text_detail::SnapshotClipboardLocked(backup, had_any_format)) {
    CloseClipboard();
    return false;
  }

  const size_t wide_bytes = (clipboard_text.size() + 1) * sizeof(wchar_t);
  HGLOBAL mem = GlobalAlloc(GMEM_MOVEABLE, wide_bytes);
  if (!mem) {
    CloseClipboard();
    return false;
  }
  auto* dst = static_cast<wchar_t*>(GlobalLock(mem));
  if (!dst) {
    GlobalFree(mem);
    CloseClipboard();
    return false;
  }
  std::memcpy(dst, clipboard_text.c_str(), wide_bytes);
  GlobalUnlock(mem);

  if (!EmptyClipboard() || !SetClipboardData(CF_UNICODETEXT, mem)) {
    GlobalFree(mem);
    if (had_any_format) windows_text_detail::RestoreClipboardLocked(backup);
    CloseClipboard();
    return false;
  }
  windows_text_detail::MarkClipboardTransientSilent();
  written_seq = GetClipboardSequenceNumber();
  CloseClipboard();

  // Send atomic paste shortcut with both VK and hardware scan codes:
  // Ctrl+Shift+V in Windows Terminal/WezTerm/mintty, Ctrl+V elsewhere.
  INPUT keys[6]{};
  UINT key_count = 4;
  if (ctrl_shift_v_terminal) {
    key_count = 6;
    keys[0].type = INPUT_KEYBOARD;
    keys[0].ki.wVk = VK_LCONTROL;
    keys[0].ki.wScan = 0x1D;
    keys[0].ki.dwExtraInfo =
        static_cast<ULONG_PTR>(kInjectedKeyboardInputMarker);

    keys[1].type = INPUT_KEYBOARD;
    keys[1].ki.wVk = VK_LSHIFT;
    keys[1].ki.wScan = 0x2A;
    keys[1].ki.dwExtraInfo =
        static_cast<ULONG_PTR>(kInjectedKeyboardInputMarker);

    keys[2].type = INPUT_KEYBOARD;
    keys[2].ki.wVk = 'V';
    keys[2].ki.wScan = 0x2F;
    keys[2].ki.dwExtraInfo =
        static_cast<ULONG_PTR>(kInjectedKeyboardInputMarker);

    keys[3] = keys[2];
    keys[3].ki.dwFlags = KEYEVENTF_KEYUP;

    keys[4] = keys[1];
    keys[4].ki.dwFlags = KEYEVENTF_KEYUP;

    keys[5] = keys[0];
    keys[5].ki.dwFlags = KEYEVENTF_KEYUP;
  } else {
    keys[0].type = INPUT_KEYBOARD;
    keys[0].ki.wVk = VK_LCONTROL;
    keys[0].ki.wScan = 0x1D;
    keys[0].ki.dwExtraInfo =
        static_cast<ULONG_PTR>(kInjectedKeyboardInputMarker);

    keys[1].type = INPUT_KEYBOARD;
    keys[1].ki.wVk = 'V';
    keys[1].ki.wScan = 0x2F;
    keys[1].ki.dwExtraInfo =
        static_cast<ULONG_PTR>(kInjectedKeyboardInputMarker);

    keys[2] = keys[1];
    keys[2].ki.dwFlags = KEYEVENTF_KEYUP;

    keys[3] = keys[0];
    keys[3].ki.dwFlags = KEYEVENTF_KEYUP;
  }

  SetLastError(ERROR_SUCCESS);
  const UINT sent = send(keys, key_count);
  // Require all key events before treating the clipboard bypass as successful,
  // so partial sends fall back cleanly.
  const bool injected = sent == key_count;
  if (!injected) {
    // Release any modifier/key left down by a partial send, in reverse order.
    if (ctrl_shift_v_terminal) {
      if (sent == 1) send(&keys[5], 1);
      else if (sent == 2) send(&keys[4], 2);
      else if (sent == 3) send(&keys[3], 3);
      else if (sent == 4) send(&keys[4], 2);
      else if (sent == 5) send(&keys[5], 1);
    } else {
      if (sent == 1) send(&keys[3], 1);
      else if (sent == 2) send(&keys[2], 2);
      else if (sent == 3) send(&keys[3], 1);
    }
  }

  if (injected) {
    // 按文本长度自适应等待 Electron/Chromium/WeChat/终端读完 CF_UNICODETEXT 再恢复，
    // 防止高负载或大段文本未消费完毕即被覆写截断。
    const DWORD wait_ms = static_cast<DWORD>(
        (std::min)(size_t{250}, size_t{100} + clipboard_text.size() / 64));
    Sleep(wait_ms);
  }

  // Check the sequence only after acquiring the clipboard lock so a concurrent
  // user copy cannot be overwritten between the check and EmptyClipboard.
  if (windows_text_detail::OpenClipboardWithRetry()) {
    if (GetClipboardSequenceNumber() == written_seq) {
      if (had_any_format) {
        windows_text_detail::RestoreClipboardLocked(backup);
      } else if (EmptyClipboard()) {
        windows_text_detail::MarkClipboardTransientSilent();
      }
    }
    CloseClipboard();
  }
  return injected;
}

}  // namespace crossdesk

#endif
