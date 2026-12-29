import Foundation
import SwiftUI
import UIKit

// MARK: - 数据模型（与安卓 FloatingKeymapStore JSON 1:1 互通）

enum FloatingWidgetType: String, Codable, CaseIterable {
    case SINGLE_KEY
    case COMBO_KEY
    case MOUSE_LEFT
    case MOUSE_RIGHT
    case MOUSE_MIDDLE
    case SCROLL_WHEEL
    case ACTION_CLIPBOARD
    case ACTION_DRAWER
    case ACTION_KEYBOARD

    var defaultTitle: String {
        switch self {
        case .SINGLE_KEY: return "单键"
        case .COMBO_KEY: return "组合键"
        case .MOUSE_LEFT: return "左键"
        case .MOUSE_RIGHT: return "右键"
        case .MOUSE_MIDDLE: return "中键"
        case .SCROLL_WHEEL: return "滚轮"
        case .ACTION_CLIPBOARD: return "粘贴板"
        case .ACTION_DRAWER: return "操作"
        case .ACTION_KEYBOARD: return "键盘"
        }
    }
}

struct FloatingKeymapWidget: Codable, Identifiable, Equatable {
    var id: String
    var type: String
    var label: String
    var key: Int
    var modifiers: [Int]
    var normX: Double
    var normY: Double
    var sizeDp: Int
    var opacity: Double

    enum CodingKeys: String, CodingKey {
        case id, type, label, key, modifiers, normX, normY, sizeDp, opacity
    }

    init(id: String = UUID().uuidString, type: String = "SINGLE_KEY", label: String = "",
         key: Int = 0, modifiers: [Int] = [], normX: Double = 0.5, normY: Double = 0.5,
         sizeDp: Int = 48, opacity: Double = 0.78) {
        self.id = id.isEmpty ? UUID().uuidString : id
        self.type = FloatingWidgetType(rawValue: type)?.rawValue ?? FloatingWidgetType.SINGLE_KEY.rawValue
        self.label = truncateScalarPrefix(label.trimmingCharacters(in: .whitespacesAndNewlines), limit: 24)
        self.key = FloatingKeymapCatalog.normalizeVk(key)
        self.modifiers = FloatingKeymapCatalog.normalizeModifiers(modifiers)
        self.normX = min(max(normX.isFinite ? normX : 0.5, 0.04), 0.96)
        self.normY = min(max(normY.isFinite ? normY : 0.5, 0.06), 0.94)
        self.sizeDp = min(max(sizeDp, 36), 88)
        self.opacity = min(max(opacity.isFinite ? opacity : 0.78, 0.20), 1.0)
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let id = try c.decodeIfPresent(String.self, forKey: .id) ?? UUID().uuidString
        let type = try c.decodeIfPresent(String.self, forKey: .type) ?? "SINGLE_KEY"
        let label = try c.decodeIfPresent(String.self, forKey: .label) ?? ""
        let key = try c.decodeIfPresent(Int.self, forKey: .key) ?? 0
        let mods = try c.decodeIfPresent([Int].self, forKey: .modifiers) ?? []
        let x = try c.decodeIfPresent(Double.self, forKey: .normX) ?? 0.5
        let y = try c.decodeIfPresent(Double.self, forKey: .normY) ?? 0.5
        let size = try c.decodeIfPresent(Int.self, forKey: .sizeDp) ?? 48
        let opacity = try c.decodeIfPresent(Double.self, forKey: .opacity) ?? 0.78
        self.init(id: id, type: type, label: label, key: key, modifiers: mods,
                  normX: x, normY: y, sizeDp: size, opacity: opacity)
    }

    var widgetType: FloatingWidgetType { FloatingWidgetType(rawValue: type) ?? .SINGLE_KEY }

    /// 与安卓 buildKeySequence 一致：修饰键在前，主键在后（若主键与修饰键重复则不重复发送）。
    var keySequence: [Int] {
        switch widgetType {
        case .SINGLE_KEY:
            let k = FloatingKeymapCatalog.normalizeVk(key)
            return k > 0 ? [k] : []
        case .COMBO_KEY:
            let mods = FloatingKeymapCatalog.normalizeModifiers(modifiers)
            let main = FloatingKeymapCatalog.normalizeVk(key)
            let includeMain = main > 0 && !mods.contains(main)
            return mods + (includeMain ? [main] : [])
        default:
            return []
        }
    }

    func displayLabel(platform: String) -> String {
        label.isEmpty ? automaticLabel(platform: platform) : label
    }

    func automaticLabel(platform: String) -> String {
        let p = platform.lowercased()
        switch widgetType {
        case .SINGLE_KEY: return FloatingKeymapCatalog.keyLabel(key, platform: p)
        case .COMBO_KEY: return FloatingKeymapCatalog.chordLabel(key, modifiers: modifiers, platform: p)
        case .MOUSE_LEFT: return "左键"
        case .MOUSE_RIGHT: return "右键"
        case .MOUSE_MIDDLE: return "中键"
        case .SCROLL_WHEEL: return "滚轮"
        case .ACTION_CLIPBOARD: return "粘贴板"
        case .ACTION_DRAWER: return "操作"
        case .ACTION_KEYBOARD: return "键盘"
        }
    }
}

struct FloatingKeymapProfile: Codable, Identifiable, Equatable {
    var id: String
    var name: String
    var widgets: [FloatingKeymapWidget]

    enum CodingKeys: String, CodingKey { case id, name, widgets }

    init(id: String = UUID().uuidString, name: String = "默认效率方案", widgets: [FloatingKeymapWidget] = []) {
        self.id = id.isEmpty ? UUID().uuidString : id
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        self.name = truncateScalarPrefix((trimmed.isEmpty ? "默认效率方案" : trimmed), limit: 32)
        self.widgets = Array(widgets.prefix(48))
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let id = try c.decodeIfPresent(String.self, forKey: .id) ?? UUID().uuidString
        let name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        let widgets = try c.decodeIfPresent([FloatingKeymapWidget].self, forKey: .widgets) ?? []
        self.init(id: id, name: name, widgets: widgets)
    }
}

struct FloatingKeymapState: Codable, Equatable {
    var enabled: Bool = false
    var globalOpacity: Double = 0.78
    var globalScale: Double = 1.0
    var activeProfileId: String = ""
    var profiles: [FloatingKeymapProfile] = []

    enum CodingKeys: String, CodingKey {
        case enabled, globalOpacity, globalScale, activeProfileId, profiles
    }

    init(enabled: Bool = false, globalOpacity: Double = 0.78, globalScale: Double = 1.0,
         activeProfileId: String = "", profiles: [FloatingKeymapProfile] = []) {
        self.enabled = enabled
        self.globalOpacity = min(max(globalOpacity.isFinite ? globalOpacity : 0.78, 0.20), 1.0)
        self.globalScale = min(max(globalScale.isFinite ? globalScale : 1.0, 0.75), 1.50)
        self.profiles = Array(profiles.prefix(16))
        if self.profiles.isEmpty {
            self.profiles = [Self.buildDefaultProfile()]
        }
        let wanted = activeProfileId
        if self.profiles.contains(where: { $0.id == wanted }) {
            self.activeProfileId = wanted
        } else {
            self.activeProfileId = self.profiles[0].id
        }
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let enabled = try c.decodeIfPresent(Bool.self, forKey: .enabled) ?? false
        let opacity = try c.decodeIfPresent(Double.self, forKey: .globalOpacity) ?? 0.78
        let scale = try c.decodeIfPresent(Double.self, forKey: .globalScale) ?? 1.0
        let active = try c.decodeIfPresent(String.self, forKey: .activeProfileId) ?? ""
        let profiles = try c.decodeIfPresent([FloatingKeymapProfile].self, forKey: .profiles) ?? []
        self.init(enabled: enabled, globalOpacity: opacity, globalScale: scale,
                  activeProfileId: active, profiles: profiles)
    }

    static func buildDefaultProfile() -> FloatingKeymapProfile {
        // 与安卓 FloatingKeymapStore.buildDefaultProfile() 完全一致
        FloatingKeymapProfile(id: "default-efficiency", name: "默认效率方案", widgets: [
            FloatingKeymapWidget(id: "w-clipboard", type: "ACTION_CLIPBOARD", label: "粘贴板",
                                 key: 0, modifiers: [], normX: 0.07, normY: 0.22, sizeDp: 48),
            FloatingKeymapWidget(id: "w-gitbash-paste", type: "COMBO_KEY", label: "GitBash粘贴",
                                 key: 0x2D, modifiers: [0xA0], normX: 0.07, normY: 0.38, sizeDp: 52),
            FloatingKeymapWidget(id: "w-copy", type: "COMBO_KEY", label: "复制",
                                 key: 67, modifiers: [0xA2], normX: 0.07, normY: 0.54, sizeDp: 46),
            FloatingKeymapWidget(id: "w-paste", type: "COMBO_KEY", label: "粘贴",
                                 key: 86, modifiers: [0xA2], normX: 0.07, normY: 0.70, sizeDp: 46),
            FloatingKeymapWidget(id: "w-win-r", type: "COMBO_KEY", label: "Win+R",
                                 key: 82, modifiers: [0x5B], normX: 0.92, normY: 0.56, sizeDp: 48),
            FloatingKeymapWidget(id: "w-prtscr", type: "SINGLE_KEY", label: "PrtScr",
                                 key: 0x2C, modifiers: [], normX: 0.92, normY: 0.72, sizeDp: 48),
            FloatingKeymapWidget(id: "w-wheel", type: "SCROLL_WHEEL", label: "滚轮条",
                                 key: 0, modifiers: [], normX: 0.83, normY: 0.64, sizeDp: 46)
        ])
    }
}

private func truncateScalarPrefix(_ text: String, limit: Int) -> String {
    var result = ""
    var count = 0
    for scalar in text.unicodeScalars {
        if count >= limit { break }
        result.unicodeScalars.append(scalar)
        count += 1
    }
    return result
}

// MARK: - VK 与标签目录（对齐安卓 KeyCatalog）

enum FloatingKeymapCatalog {
    static func normalizeVk(_ code: Int) -> Int {
        guard (0...255).contains(code) else { return 0 }
        switch code {
        case 0x10: return 0xA0
        case 0x11: return 0xA2
        case 0x12: return 0xA4
        case 91: return 0x5B
        default: return code
        }
    }

    static func normalizeModifiers(_ modifiers: [Int]) -> [Int] {
        var ctrl = false, shift = false, alt = false, win = false
        for raw in modifiers {
            switch normalizeVk(raw) {
            case 0xA2, 0xA3: ctrl = true
            case 0xA0, 0xA1: shift = true
            case 0xA4, 0xA5: alt = true
            case 0x5B, 0x5C: win = true
            default: break
            }
        }
        var out: [Int] = []
        if ctrl { out.append(0xA2) }
        if shift { out.append(0xA0) }
        if alt { out.append(0xA4) }
        if win { out.append(0x5B) }
        return out
    }

    private static let specialLabels: [Int: String] = [
        0x1B: "Esc", 0x09: "Tab", 0x14: "Caps", 0x20: "Space", 0x0D: "Enter", 0x08: "Bksp",
        0x2D: "Ins", 0x2E: "Del", 0x24: "Home", 0x23: "End", 0x21: "PgUp", 0x22: "PgDn",
        0x2C: "PrtScr", 0x91: "ScrLk", 0x13: "Pause",
        0x26: "↑", 0x28: "↓", 0x25: "←", 0x27: "→",
        0xBA: ";", 0xBB: "=", 0xBC: ",", 0xBD: "-", 0xBE: ".", 0xBF: "/", 0xC0: "`",
        0xDB: "[", 0xDC: "\\", 0xDD: "]", 0xDE: "'",
        0x90: "NumLk", 0x6A: "N*", 0x6B: "N+", 0x6D: "N-", 0x6E: "N.", 0x6F: "N/"
    ]

    static func modifierName(_ code: Int, platform: String) -> String {
        switch normalizeVk(code) {
        case 0xA2, 0xA3: return "Ctrl"
        case 0xA0, 0xA1: return "Shift"
        case 0xA4, 0xA5: return platform == "macos" ? "Option" : "Alt"
        case 0x5B, 0x5C: return platform == "macos" ? "Cmd" : (platform == "linux" ? "Super" : "Win")
        default: return ""
        }
    }

    static func keyLabel(_ code: Int, platform: String) -> String {
        let n = normalizeVk(code)
        if n == 0 { return "" }
        let mod = modifierName(n, platform: platform)
        if !mod.isEmpty { return mod }
        if platform == "macos" && n == 0x08 { return "Delete" }
        if let s = specialLabels[n] { return s }
        if n >= 65 && n <= 90 { return String(UnicodeScalar(n)!) }
        if n >= 48 && n <= 57 { return String(UnicodeScalar(n)!) }
        if n >= 0x70 && n <= 0x87 { return "F\(n - 0x70 + 1)" }
        if n >= 0x60 && n <= 0x69 { return "N\(n - 0x60)" }
        return String(format: "0x%X", n)
    }

    static func chordLabel(_ key: Int, modifiers: [Int], platform: String) -> String {
        let mods = normalizeModifiers(modifiers)
        let main = normalizeVk(key)
        var parts = mods.map { modifierName($0, platform: platform) }.filter { !$0.isEmpty }
        if main != 0 && !mods.contains(main) {
            let k = keyLabel(main, platform: platform)
            if !k.isEmpty { parts.append(k) }
        }
        return parts.isEmpty ? keyLabel(key, platform: platform) : parts.joined(separator: "+")
    }

    struct KeyOption: Identifiable, Hashable {
        let id: Int
        let label: String
    }

    /// 可选键目录，供编辑悬浮单键/组合键时使用。
    static var catalogEntries: [KeyOption] {
        var list: [KeyOption] = [
            KeyOption(id: 0x1B, label: "Esc"), KeyOption(id: 0x09, label: "Tab"), KeyOption(id: 0x14, label: "Caps Lock"),
            KeyOption(id: 0x20, label: "Space"), KeyOption(id: 0x0D, label: "Enter"), KeyOption(id: 0x08, label: "Backspace"),
            KeyOption(id: 0x2D, label: "Insert"), KeyOption(id: 0x2E, label: "Delete"), KeyOption(id: 0x24, label: "Home"),
            KeyOption(id: 0x23, label: "End"), KeyOption(id: 0x21, label: "PageUp"), KeyOption(id: 0x22, label: "PageDown"),
            KeyOption(id: 0x2C, label: "Print Screen"), KeyOption(id: 0x13, label: "Pause"),
            KeyOption(id: 0x26, label: "↑"), KeyOption(id: 0x28, label: "↓"), KeyOption(id: 0x25, label: "←"), KeyOption(id: 0x27, label: "→")
        ]
        for c in 65...90 { if let u = UnicodeScalar(c) { list.append(KeyOption(id: c, label: String(u))) } }
        for c in 48...57 { if let u = UnicodeScalar(c) { list.append(KeyOption(id: c, label: String(u))) } }
        for f in 1...24 { list.append(KeyOption(id: 0x70 + f - 1, label: "F\(f)")) }
        list.append(contentsOf: [
            KeyOption(id: 0xBA, label: ";"), KeyOption(id: 0xBB, label: "="), KeyOption(id: 0xBD, label: "-"),
            KeyOption(id: 0xBF, label: "/"), KeyOption(id: 0xC0, label: "`"), KeyOption(id: 0xDB, label: "["), KeyOption(id: 0xDD, label: "]")
        ])
        list.append(contentsOf: [
            KeyOption(id: 0xA2, label: "Ctrl"), KeyOption(id: 0xA0, label: "Shift"),
            KeyOption(id: 0xA4, label: "Alt"), KeyOption(id: 0x5B, label: "Win")
        ])
        return list
    }

    static let modifierOptions: [KeyOption] = [
        KeyOption(id: 0xA2, label: "Ctrl"), KeyOption(id: 0xA0, label: "Shift"),
        KeyOption(id: 0xA4, label: "Alt"), KeyOption(id: 0x5B, label: "Win")
    ]
}

// MARK: - 本地持久化 Store（与方案 B 同步直接互通）

final class FloatingKeymapStoreModel: ObservableObject {
    @Published private(set) var state = FloatingKeymapState()
    @Published private(set) var saveFailed = false
    /// 仅在从电脑端拉取并应用远端存档时递增，供编辑器区分本地保存与远端覆盖。
    @Published private(set) var remoteRevision: UInt64 = 0

    init() {
        reloadFromDefaults()
    }

    func reloadFromDefaults() {
        let data = Data(CrossDeskKeymapVault.localFloatingKeymapJSON().utf8)
        do {
            let normalized = try JSONDecoder().decode(FloatingKeymapState.self, from: data)
            if normalized != state { state = normalized }
            if saveFailed { saveFailed = false }
        } catch {
            preconditionFailure("Cannot decode normalized floating keymap: \(error)")
        }
    }

    func reloadFromRemoteHost() {
        reloadFromDefaults()
        remoteRevision &+= 1
    }

    private var activeProfileIndex: Int {
        // The normalized layout always contains its active profile.
        state.profiles.firstIndex { $0.id == state.activeProfileId }!
    }

    var activeProfile: FloatingKeymapProfile { state.profiles[activeProfileIndex] }

    func save() {
        if !replaceState(state) {
            reloadFromDefaults()
            saveFailed = true
        }
    }

    func replaceState(_ next: FloatingKeymapState) -> Bool {
        // Publish only the canonical IDs returned by the shared parser.
        guard let data = try? JSONEncoder().encode(next),
              CrossDeskKeymapVault.setLocalFloatingKeymapJSON(String(decoding: data, as: UTF8.self)) else {
            return false
        }
        reloadFromDefaults()
        return true
    }

    func setEnabled(_ enabled: Bool) {
        state.enabled = enabled
        save()
    }

    func selectProfile(_ id: String) {
        guard state.profiles.contains(where: { $0.id == id }) else { return }
        state.activeProfileId = id
        save()
    }

    func updateGlobal(opacity: Double? = nil, scale: Double? = nil) {
        if let opacity { state.globalOpacity = min(max(opacity, 0.20), 1.0) }
        if let scale { state.globalScale = min(max(scale, 0.75), 1.50) }
        save()
    }

    func updateProfile(name: String? = nil, widgets: [FloatingKeymapWidget]) {
        let idx = activeProfileIndex
        if let name {
            let clean = truncateScalarPrefix(name.trimmingCharacters(in: .whitespacesAndNewlines), limit: 32)
            if !clean.isEmpty { state.profiles[idx].name = clean }
        }
        state.profiles[idx].widgets = Array(widgets.prefix(48)).map { widget in
            var w = widget
            w.normX = min(max(w.normX, 0.04), 0.96)
            w.normY = min(max(w.normY, 0.06), 0.94)
            w.sizeDp = min(max(w.sizeDp, 36), 88)
            w.opacity = min(max(w.opacity, 0.20), 1.0)
            w.modifiers = FloatingKeymapCatalog.normalizeModifiers(w.modifiers)
            w.label = truncateScalarPrefix(w.label.trimmingCharacters(in: .whitespacesAndNewlines), limit: 24)
            return w
        }
        save()
    }

    func createProfile(name: String) {
        guard state.profiles.count < 16 else { return }
        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let p = FloatingKeymapProfile(name: clean.isEmpty ? "新建方案\(state.profiles.count + 1)" : clean, widgets: [])
        state.profiles.append(p)
        state.activeProfileId = p.id
        save()
    }

    func duplicateActiveProfile() {
        guard state.profiles.count < 16 else { return }
        let src = activeProfile
        let widgets = src.widgets.map { var w = $0; w.id = UUID().uuidString; return w }
        let p = FloatingKeymapProfile(name: truncateScalarPrefix(src.name + " 副本", limit: 32), widgets: widgets)
        state.profiles.append(p)
        state.activeProfileId = p.id
        save()
    }

    func deleteActiveProfile() {
        var next = state
        if next.profiles.count == 1 {
            next.profiles = [FloatingKeymapState.buildDefaultProfile()]
        } else {
            next.profiles.remove(at: activeProfileIndex)
        }
        next.activeProfileId = next.profiles[0].id
        state = next
        save()
    }

    func resetToDefaultWidgets() {
        updateProfile(widgets: FloatingKeymapState.buildDefaultProfile().widgets)
    }

    func exportJSONString() -> String {
        CrossDeskKeymapVault.localFloatingKeymapJSON()
    }
}
