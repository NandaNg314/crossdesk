import AVFoundation
import Combine
import CoreImage
import CoreVideo
import CryptoKit
import Foundation
import Network
import Security
import UIKit

struct RemoteCursorBitmap {
    let image: UIImage
    let hotspot: CGPoint
}

enum MouseControlMode: String, CaseIterable, Identifiable, Codable {
    case relative
    case absolute

    private static let defaultsKey = "crossdesk.mobile.mouse-control-mode"

    var id: String { rawValue }

    var title: String {
        switch self {
        case .absolute: return NSLocalizedString("绝对位置", comment: "")
        case .relative: return NSLocalizedString("相对位置", comment: "")
        }
    }

    var detail: String {
        switch self {
        case .absolute:
            return NSLocalizedString("触摸位置直接对应远端屏幕位置，适合快速定位。", comment: "")
        case .relative:
            return NSLocalizedString("像触控板一样滑动光标，点击时操作当前光标位置。", comment: "")
        }
    }

    static var saved: MouseControlMode {
        guard let rawValue = UserDefaults.standard.string(forKey: defaultsKey),
              let mode = MouseControlMode(rawValue: rawValue) else {
            return .relative
        }
        return mode
    }

    func save() {
        UserDefaults.standard.set(rawValue, forKey: Self.defaultsKey)
    }
}

enum VideoAdaptationPolicy: String, CaseIterable, Identifiable, Codable {
    case frameRatePriority
    case qualityPriority
    case balanced

    private static let defaultsKey = "crossdesk.mobile.video-adaptation-policy"

    var id: String { rawValue }

    var title: String {
        switch self {
        case .frameRatePriority: return NSLocalizedString("帧率优先", comment: "")
        case .qualityPriority: return NSLocalizedString("画质优先", comment: "")
        case .balanced: return NSLocalizedString("平衡", comment: "")
        }
    }

    var detail: String {
        switch self {
        case .frameRatePriority:
            return NSLocalizedString("优先保持画面流畅，带宽或编码压力较大时会更积极地降低分辨率。", comment: "")
        case .qualityPriority:
            return NSLocalizedString("始终保持较高分辨率，带宽不足时通过降低帧率来保证画面清晰度。", comment: "")
        case .balanced:
            return NSLocalizedString("兼顾清晰度和流畅度，只在持续压力下逐步降低分辨率。", comment: "")
        }
    }

    var bridgeValue: CrossDeskVideoAdaptationPolicy {
        switch self {
        case .frameRatePriority: return .frameRatePriority
        case .qualityPriority: return .qualityPriority
        case .balanced: return .balanced
        }
    }

    static var saved: VideoAdaptationPolicy {
        guard let rawValue = UserDefaults.standard.string(forKey: defaultsKey),
              let policy = VideoAdaptationPolicy(rawValue: rawValue) else {
            return .qualityPriority
        }
        return policy
    }

    func save() {
        UserDefaults.standard.set(rawValue, forKey: Self.defaultsKey)
    }
}

struct MobileSessionPreferences: Codable {
    struct OrbPlacement: Codable {
        static let margin: CGFloat = 39
        let dockedLeading: Bool
        private let y: CGFloat
        private let verticalFraction: CGFloat?

        init(dockedLeading: Bool, y: CGFloat, height: CGFloat) {
            self.dockedLeading = dockedLeading
            self.y = y
            let travel = height - 2 * Self.margin
            verticalFraction = travel > 0 ? min(max((y - Self.margin) / travel, 0), 1) : nil
        }

        func centerY(in height: CGFloat) -> CGFloat {
            // Older profiles saved only the absolute center.
            guard let verticalFraction else { return y }
            return Self.margin + verticalFraction * max(0, height - 2 * Self.margin)
        }
    }

    private static let orbPlacementKey = "crossdesk.mobile.status-orb-placement"
    private static let mouseBarCenterKey = "crossdesk.mobile.manual-mouse-bar-center"
    private static let collapsedMouseCenterKey = "crossdesk.mobile.collapsed-mouse-center"

    var mouseControlMode = MouseControlMode.relative
    var virtualMouseVisible = true
    private var storedVirtualMouseExpanded: Bool?
    var virtualMouseExpanded: Bool {
        get { storedVirtualMouseExpanded ?? true }
        set { storedVirtualMouseExpanded = newValue }
    }
    // Keep older device profiles decodable and their game overlay clear.
    private var storedGameMouseVisible: Bool?
    var gameMouseVisible: Bool {
        get { storedGameMouseVisible ?? false }
        set { storedGameMouseVisible = newValue }
    }
    // Older profiles have no placement and use the default control positions.
    var statusOrbPlacement: OrbPlacement?
    private var storedAudioEnabled: Bool?
    var audioEnabled: Bool {
        get { storedAudioEnabled ?? true }
        set { storedAudioEnabled = newValue }
    }
    private var storedClipboardSync: Bool?
    var clipboardSync: Bool {
        get { storedClipboardSync ?? false }
        set { storedClipboardSync = newValue }
    }
    // 持久化归一化 [0, 1] 坐标；兼容历史绝对像素坐标（x > 1 || y > 1）。
    var manualMouseBarCenter: CGPoint?
    var collapsedMouseCenter: CGPoint?

    static func normalizedMouseCenter(_ center: CGPoint, in size: CGSize) -> CGPoint {
        guard size.width.isFinite, size.height.isFinite, size.width > 0, size.height > 0,
              center.x.isFinite, center.y.isFinite else { return CGPoint(x: 0.5, y: 0.5) }
        return CGPoint(x: min(max(center.x / size.width, 0), 1),
                       y: min(max(center.y / size.height, 0), 1))
    }

    static func resolvedMouseCenter(_ stored: CGPoint?, in size: CGSize) -> CGPoint? {
        guard let stored, size.width.isFinite, size.height.isFinite, size.width > 0, size.height > 0,
              stored.x.isFinite, stored.y.isFinite else { return nil }
        if stored.x > 1 || stored.y > 1 { return stored }
        return CGPoint(x: min(max(stored.x, 0), 1) * size.width,
                       y: min(max(stored.y, 0), 1) * size.height)
    }

    @discardableResult
    mutating func migrateLegacyMouseCenters(in size: CGSize) -> Bool {
        guard size.width.isFinite, size.height.isFinite, size.width > 0, size.height > 0 else { return false }
        var changed = false
        if let manual = manualMouseBarCenter,
           !manual.x.isFinite || !manual.y.isFinite || manual.x > 1 || manual.y > 1 {
            manualMouseBarCenter = Self.normalizedMouseCenter(manual, in: size)
            changed = true
        }
        if let collapsed = collapsedMouseCenter,
           !collapsed.x.isFinite || !collapsed.y.isFinite || collapsed.x > 1 || collapsed.y > 1 {
            collapsedMouseCenter = Self.normalizedMouseCenter(collapsed, in: size)
            changed = true
        }
        return changed
    }
    private var storedFixedMousePointer: Bool?
    private var storedMouseBarFollowsPointer: Bool?
    private var uuMouseMigrated: Bool?
    var fixedMousePointer: Bool {
        get { storedFixedMousePointer ?? false }
        set {
            storedFixedMousePointer = newValue
            storedMouseBarFollowsPointer = false
        }
    }
    var mouseBarFollowsPointer: Bool {
        get { !fixedMousePointer && (storedMouseBarFollowsPointer ?? true) }
        set {
            storedMouseBarFollowsPointer = newValue
            if newValue { storedFixedMousePointer = false }
        }
    }
    private var storedInvertWheel: Bool?
    var invertWheel: Bool {
        get { storedInvertWheel ?? false }
        set { storedInvertWheel = newValue }
    }
    private var storedSwapCtrlAndCommand: Bool?
    var swapCtrlAndCommand: Bool {
        get { storedSwapCtrlAndCommand ?? false }
        set { storedSwapCtrlAndCommand = newValue }
    }
    // Keep the Windows/Linux shortcut preference from silently changing Mac sessions.
    private var storedSwapMacCtrlCmd: Bool?
    var swapMacCtrlCmd: Bool {
        get { storedSwapMacCtrlCmd ?? false }
        set { storedSwapMacCtrlCmd = newValue }
    }
    private static let orientationKey = "crossdesk.mobile.session-orientation"
    private var storedAutoRotate: Bool?
    private var storedOrientation: SessionOrientation?
    var orientation: SessionOrientation {
        get {
            if let storedOrientation { return storedOrientation }
            // Only the original landscape switch explicitly requested landscape.
            if let storedAutoRotate { return storedAutoRotate ? .automatic : .portrait }
            return UserDefaults.standard.bool(forKey: "crossdesk.mobile.auto-landscape") ? .landscapeRight : .automatic
        }
        set { storedOrientation = newValue }
    }
    @MainActor var autoRotate: Bool {
        get { orientation == .automatic }
        set {
            storedAutoRotate = newValue
            storedOrientation = newValue ? .automatic : .current
        }
    }
    var fixedPicture = false
    var gameMode = false
    var nativeTouch = false
    private var storedAutoKeyboard: Bool?
    var autoKeyboard: Bool {
        get { storedAutoKeyboard ?? false }
        set { storedAutoKeyboard = newValue }
    }
    // Profiles saved while adaptation was automatic omit this key.
    private var videoAdaptationPolicy: VideoAdaptationPolicy?
    var videoPreference: VideoAdaptationPolicy {
        get { videoAdaptationPolicy ?? .qualityPriority }
        set { videoAdaptationPolicy = newValue }
    }
    var savedVideoQuality = -1
    var savedVideoRate = 30
    private var storedSavedVideoMaxBitrateBps: Int?
    var savedVideoMaxBitrateBps: Int {
        get { storedSavedVideoMaxBitrateBps ?? 0 }
        set {
            storedSavedVideoMaxBitrateBps = (0...RemoteVideoSettings.maxBitrateLimitBps).contains(newValue) ? newValue : 0
        }
    }
    private var storedFillScreen: Bool?
    var fillScreen: Bool {
        get { storedFillScreen ?? false }
        set { storedFillScreen = newValue }
    }
    // 旧数据缺少字段时回落到 Android 对齐的默认弹道参数。
    private var storedPointerSensitivity: Double?
    var pointerSensitivity: Double {
        get { PointerBallistics.clampSensitivity(storedPointerSensitivity ?? PointerBallistics.defaultSensitivity) }
        set { storedPointerSensitivity = PointerBallistics.clampSensitivity(newValue) }
    }
    private var storedPointerAcceleration: Bool?
    var pointerAcceleration: Bool {
        get { storedPointerAcceleration ?? PointerBallistics.defaultAcceleration }
        set { storedPointerAcceleration = newValue }
    }

    static var global: Self {
        let defaults = UserDefaults.standard
        let migrationKey = "crossdesk.mobile.uu-mouse-migrated-v1"
        if !defaults.bool(forKey: migrationKey) {
            defaults.set(true, forKey: "crossdesk.mobile.mouse-bar-follows-pointer")
            defaults.set(true, forKey: "crossdesk.mobile.virtual-mouse-expanded")
            defaults.set(true, forKey: migrationKey)
        }
        let decoder = JSONDecoder()
        let orbPlacement = defaults.data(forKey: orbPlacementKey).flatMap {
            try? decoder.decode(OrbPlacement.self, from: $0)
        }
        let mouseBarCenter = defaults.data(forKey: mouseBarCenterKey).flatMap {
            try? decoder.decode(CGPoint.self, from: $0)
        }
        let collapsedMouseCenter = defaults.data(forKey: collapsedMouseCenterKey).flatMap {
            try? decoder.decode(CGPoint.self, from: $0)
        }
        let rate = defaults.integer(forKey: "crossdesk.mobile.video-frame-rate")
        let maxBitrate = defaults.integer(forKey: "crossdesk.mobile.video-max-bitrate-bps")
        return Self(mouseControlMode: .saved,
                    virtualMouseVisible: defaults.object(forKey: "crossdesk.mobile.virtual-mouse-visible") as? Bool ?? true,
                    storedVirtualMouseExpanded: defaults.object(forKey: "crossdesk.mobile.virtual-mouse-expanded") as? Bool,
                    storedGameMouseVisible: defaults.bool(forKey: "crossdesk.mobile.game-mouse-visible"),
                    statusOrbPlacement: orbPlacement,
                    storedAudioEnabled: defaults.object(forKey: "crossdesk.mobile.audio-enabled") as? Bool,
                    storedClipboardSync: defaults.object(forKey: "crossdesk.mobile.clipboard-sync") as? Bool,
                    manualMouseBarCenter: mouseBarCenter,
                    collapsedMouseCenter: collapsedMouseCenter,
                    storedFixedMousePointer: defaults.bool(forKey: "crossdesk.mobile.fixed-mouse-pointer"),
                    storedMouseBarFollowsPointer: defaults.object(forKey: "crossdesk.mobile.mouse-bar-follows-pointer") as? Bool,
                    uuMouseMigrated: true,
                    storedInvertWheel: defaults.bool(forKey: "crossdesk.mobile.invert-wheel"),
                    storedSwapCtrlAndCommand: defaults.bool(forKey: "crossdesk.mobile.swap-ctrl-command"),
                    storedSwapMacCtrlCmd: defaults.bool(forKey: "crossdesk.mobile.swap-mac-ctrl-cmd"),
                    storedAutoRotate: defaults.object(forKey: "crossdesk.mobile.auto-rotate") as? Bool,
                    storedOrientation: defaults.string(forKey: orientationKey).flatMap(SessionOrientation.init(rawValue:)),
                    fixedPicture: defaults.bool(forKey: "crossdesk.mobile.fixed-picture"),
                    gameMode: defaults.bool(forKey: "crossdesk.mobile.game-mode"),
                    nativeTouch: defaults.bool(forKey: "crossdesk.mobile.native-touch"),
                    storedAutoKeyboard: defaults.bool(forKey: "crossdesk.mobile.auto-keyboard"),
                    videoAdaptationPolicy: .saved,
                    savedVideoQuality: defaults.object(forKey: "crossdesk.mobile.video-quality") as? Int ?? -1,
                    savedVideoRate: RemoteVideoSettings.isValidFrameRate(rate) ? rate : 30,
                    storedSavedVideoMaxBitrateBps: (0...RemoteVideoSettings.maxBitrateLimitBps).contains(maxBitrate) ? maxBitrate : 0,
                    storedFillScreen: defaults.object(forKey: "crossdesk.mobile.fill-screen") as? Bool,
                    storedPointerSensitivity: defaults.object(forKey: "crossdesk.mobile.pointer-sensitivity") as? Double,
                    storedPointerAcceleration: defaults.object(forKey: "crossdesk.mobile.pointer-acceleration") as? Bool)
    }

    @discardableResult
    mutating func applyUUMouseMigrationIfNeeded() -> Bool {
        guard uuMouseMigrated != true else { return false }
        if !fixedMousePointer {
            storedMouseBarFollowsPointer = true
            storedVirtualMouseExpanded = true
        }
        uuMouseMigrated = true
        return true
    }

    func saveGlobal() {
        let defaults = UserDefaults.standard
        let encoder = JSONEncoder()
        mouseControlMode.save()
        videoPreference.save()
        defaults.set(virtualMouseVisible, forKey: "crossdesk.mobile.virtual-mouse-visible")
        defaults.set(virtualMouseExpanded, forKey: "crossdesk.mobile.virtual-mouse-expanded")
        defaults.set(gameMouseVisible, forKey: "crossdesk.mobile.game-mouse-visible")
        defaults.set(statusOrbPlacement.flatMap { try? encoder.encode($0) }, forKey: Self.orbPlacementKey)
        defaults.set(manualMouseBarCenter.flatMap { try? encoder.encode($0) }, forKey: Self.mouseBarCenterKey)
        defaults.set(collapsedMouseCenter.flatMap { try? encoder.encode($0) }, forKey: Self.collapsedMouseCenterKey)
        defaults.set(fixedMousePointer, forKey: "crossdesk.mobile.fixed-mouse-pointer")
        defaults.set(mouseBarFollowsPointer, forKey: "crossdesk.mobile.mouse-bar-follows-pointer")
        defaults.set(invertWheel, forKey: "crossdesk.mobile.invert-wheel")
        defaults.set(swapCtrlAndCommand, forKey: "crossdesk.mobile.swap-ctrl-command")
        defaults.set(swapMacCtrlCmd, forKey: "crossdesk.mobile.swap-mac-ctrl-cmd")
        defaults.set(orientation == .automatic, forKey: "crossdesk.mobile.auto-rotate")
        defaults.set(orientation.rawValue, forKey: Self.orientationKey)
        defaults.set(fixedPicture, forKey: "crossdesk.mobile.fixed-picture")
        defaults.set(gameMode, forKey: "crossdesk.mobile.game-mode")
        defaults.set(nativeTouch, forKey: "crossdesk.mobile.native-touch")
        defaults.set(autoKeyboard, forKey: "crossdesk.mobile.auto-keyboard")
        defaults.set(savedVideoQuality, forKey: "crossdesk.mobile.video-quality")
        defaults.set(savedVideoRate, forKey: "crossdesk.mobile.video-frame-rate")
        defaults.set(savedVideoMaxBitrateBps, forKey: "crossdesk.mobile.video-max-bitrate-bps")
        defaults.set(audioEnabled, forKey: "crossdesk.mobile.audio-enabled")
        defaults.set(clipboardSync, forKey: "crossdesk.mobile.clipboard-sync")
        defaults.set(fillScreen, forKey: "crossdesk.mobile.fill-screen")
        defaults.set(pointerSensitivity, forKey: "crossdesk.mobile.pointer-sensitivity")
        defaults.set(pointerAcceleration, forKey: "crossdesk.mobile.pointer-acceleration")
    }
}

struct RemoteVideoFrame {
    let pixelBuffer: CVPixelBuffer
    let encodedSize: CGSize
    let id: UInt64
    let captureUptime: TimeInterval
}

/// Only the native video view observes individual foreground frames.
final class RemoteVideoFrames: ObservableObject {
    @Published fileprivate(set) var latest: RemoteVideoFrame?
}

private enum RecentConnectionStore {
    private static let thumbnails = ThumbnailFileStore(directory:
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("RecentConnectionThumbnails", isDirectory: true))
    private static let context = CIContext(options: [.cacheIntermediates: false])

    static func thumbnailURL(fileName: String) -> URL {
        thumbnails.url(for: fileName)
    }

    static func captureThumbnail(from pixelBuffer: CVPixelBuffer, name: String,
                                 completion: @escaping (String?) -> Void) {
        thumbnails.save(fileName: name, makeData: {
            let image = CIImage(cvPixelBuffer: pixelBuffer)
            let targetSize = CGSize(width: 640, height: 360)
            guard image.extent.width > 0, image.extent.height > 0 else { return nil }
            // Scale before materializing a bitmap to avoid a full-size frame copy.
            let scale = max(targetSize.width / image.extent.width,
                            targetSize.height / image.extent.height)
            let scaled = image.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
            let cropRect = CGRect(x: scaled.extent.midX - targetSize.width / 2,
                                  y: scaled.extent.midY - targetSize.height / 2,
                                  width: targetSize.width, height: targetSize.height).integral
            guard let thumbnailImage = context.createCGImage(scaled.cropped(to: cropRect),
                                                              from: cropRect) else { return nil }
            return UIImage(cgImage: thumbnailImage).jpegData(compressionQuality: 0.78)
        }) { name in
            DispatchQueue.main.async { completion(name) }
        }
    }

    static func removeLegacyThumbnails() {
        thumbnails.removeLegacyFiles()
    }

    static func removeThumbnail(named name: String) {
        thumbnails.remove(fileName: name)
    }

    static func removeAllThumbnails(completion: @escaping (Bool) -> Void) {
        thumbnails.removeAll { success in
            DispatchQueue.main.async { completion(success) }
        }
    }

}

private enum ConnectionCredentialStore {
    private static let service = "cn.crossdesk.mobile.saved-password"
    private static let fallbackLock = NSLock()
    private static var cachedFallbackDir: URL?
    private static var cachedFallbackTag: String = "none"

    static func password(for account: String) throws -> String? {
        var attributes = query(for: account)
        attributes[kSecReturnData as String] = true
        attributes[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(attributes as CFDictionary, &result)
        if status == errSecSuccess, let data = result as? Data,
           let value = String(data: data, encoding: .utf8) {
            return value
        }
        // Keychain 不可用（如无 SEP 或缺少标准 TeamID 前缀）或未命中时回退私有沙盒文件。
        if status != errSecItemNotFound {
            let (data, tag) = readFallback(for: account)
            NSLog("CrossDesk saved-password read keychain status=%d fallback root=%@ hit=%d",
                  Int(status), tag, data != nil ? 1 : 0)
            if let data, let value = String(data: data, encoding: .utf8) {
                return value
            }
            return nil
        }
        let (data, _) = readFallback(for: account)
        if let data, let value = String(data: data, encoding: .utf8) {
            return value
        }
        return nil
    }

    private static func query(for account: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: account]
    }

    @discardableResult
    static func save(password: String, for account: String) -> Bool {
        let data = Data(password.utf8)
        let query = query(for: account)
        let value = [kSecValueData as String: data]
        var status = SecItemUpdate(query as CFDictionary, value as CFDictionary)
        if status == errSecItemNotFound {
            var attributes = query.merging(value) { _, new in new }
            attributes[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            status = SecItemAdd(attributes as CFDictionary, nil)
        }
        if status == errSecSuccess {
            _ = deleteFallback(for: account)
            return true
        }
        let (ok, tag) = writeFallback(data, for: account)
        NSLog("CrossDesk saved-password save keychain status=%d fallback root=%@ ok=%d",
              Int(status), tag, ok ? 1 : 0)
        return ok
    }

    @discardableResult
    static func removePassword(for account: String) -> Bool {
        _ = SecItemDelete(query(for: account) as CFDictionary)
        return deleteFallback(for: account)
    }

    private static func resolveFallbackDirectory() -> (url: URL?, tag: String) {
        let fm = FileManager.default
        if let dir = cachedFallbackDir {
            var isDir: ObjCBool = false
            if fm.fileExists(atPath: dir.path, isDirectory: &isDir), isDir.boolValue {
                return (dir, cachedFallbackTag)
            }
            cachedFallbackDir = nil
            cachedFallbackTag = "none"
        }

        let candidates: [(FileManager.SearchPathDirectory, String, String)] = [
            (.applicationSupportDirectory, "CrossDeskMobile/.cred_fallback", "AS"),
            (.documentDirectory, ".cred_fallback", "Docs"),
            (.cachesDirectory, "CrossDeskMobile/.cred_fallback", "Caches"),
        ]

        for (searchDir, subpath, tag) in candidates {
            guard let base = fm.urls(for: searchDir, in: .userDomainMask).first else {
                NSLog("CrossDesk saved-password fallback dir[%@] unavailable (empty base)", tag)
                continue
            }
            let dir = base.appendingPathComponent(subpath, isDirectory: true)
            var isDir: ObjCBool = false
            if !fm.fileExists(atPath: dir.path, isDirectory: &isDir) {
                do {
                    // 先不传 posixPermissions 创建多级目录，避免移植环境权限属性导致创建失败。
                    try fm.createDirectory(at: dir, withIntermediateDirectories: true, attributes: nil)
                    isDir = true
                } catch {
                    let nsError = error as NSError
                    NSLog("CrossDesk saved-password fallback dir[%@] create failed domain=%@ code=%ld",
                          tag, nsError.domain, nsError.code)
                    continue
                }
            }
            guard isDir.boolValue else {
                NSLog("CrossDesk saved-password fallback dir[%@] path is not a directory", tag)
                continue
            }
            try? fm.setAttributes([.posixPermissions: 0o700], ofItemAtPath: dir.path)
            var dirURL = dir
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? dirURL.setResourceValues(values)

            let probeURL = dir.appendingPathComponent(".write_probe", isDirectory: false)
            let probeData = Data("ok".utf8)
            do {
                try probeData.write(to: probeURL, options: .atomic)
                let readBack = try Data(contentsOf: probeURL)
                try? fm.removeItem(at: probeURL)
                guard readBack.count == probeData.count else {
                    NSLog("CrossDesk saved-password fallback dir[%@] probe read mismatch", tag)
                    continue
                }
            } catch {
                let nsError = error as NSError
                NSLog("CrossDesk saved-password fallback dir[%@] probe failed domain=%@ code=%ld",
                      tag, nsError.domain, nsError.code)
                continue
            }

            cachedFallbackDir = dir
            cachedFallbackTag = tag
            NSLog("CrossDesk saved-password fallback dir selected root=%@", tag)
            return (dir, tag)
        }
        return (nil, "none")
    }

    private static func fallbackURL(for account: String) -> (url: URL?, tag: String) {
        let resolved = resolveFallbackDirectory()
        guard let dir = resolved.url else { return (nil, resolved.tag) }
        let digest = SHA256.hash(data: Data("\(service)\0\(account)".utf8))
        let hex = digest.map { String(format: "%02x", $0) }.joined()
        return (dir.appendingPathComponent("\(hex).bin", isDirectory: false), resolved.tag)
    }

    private static func writeFallback(_ data: Data, for account: String) -> (Bool, String) {
        fallbackLock.lock()
        defer { fallbackLock.unlock() }
        let (url, tag) = fallbackURL(for: account)
        guard let url else { return (false, tag) }
        do {
            // 不使用硬件文件保护，避免无 SEP 设备写入失败。
            try data.write(to: url, options: .atomic)
            // 权限与排除备份尽力而为，失败不影响返回 true。
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
            var fileURL = url
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? fileURL.setResourceValues(values)
            return (true, tag)
        } catch {
            let nsError = error as NSError
            NSLog("CrossDesk saved-password fallback write failed root=%@ domain=%@ code=%ld",
                  tag, nsError.domain, nsError.code)
            return (false, tag)
        }
    }

    private static func readFallback(for account: String) -> (Data?, String) {
        fallbackLock.lock()
        defer { fallbackLock.unlock() }
        let (url, tag) = fallbackURL(for: account)
        guard let url else { return (nil, tag) }
        return (try? Data(contentsOf: url), tag)
    }

    private static func deleteFallback(for account: String) -> Bool {
        fallbackLock.lock()
        defer { fallbackLock.unlock() }
        let (url, _) = fallbackURL(for: account)
        guard let url else { return false }
        let fm = FileManager.default
        guard fm.fileExists(atPath: url.path) else { return true }
        return (try? fm.removeItem(at: url)) != nil
    }

}

private final class RemoteAudioPlayer {
    let queue = DispatchQueue(label: "cn.crossdesk.mobile.audio", qos: .userInitiated)
    private let player = AVAudioPlayerNode()
    private var engine: AVAudioEngine?
    // Older iOS mixers require a Float32 player connection.
    private let format = AVAudioFormat(standardFormatWithSampleRate: 48_000, channels: 2)!
    private let prebufferFrames: AVAudioFrameCount = 1_920 // 40 ms
    private let maxBufferedFrames: AVAudioFrameCount = 9_600 // 200 ms
    private var enabled = false
    private var queuedFrames: AVAudioFrameCount = 0
    private var generation: UInt64 = 0

    func setEnabled(_ value: Bool) {
        queue.async {
            guard self.enabled != value else { return }
            self.enabled = value
            if value {
                self.startEngineIfNeeded()
            } else {
                self.resetPlayout()
                self.engine?.stop()
            }
        }
    }

    func endSession() {
        queue.async {
            self.enabled = false
            self.resetPlayout()
            self.engine?.stop()
            try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])
        }
    }

    // The bridge delivers owned PCM on the same queue as all playback controls.
    func enqueue(_ data: Data, receivedAt: TimeInterval) {
        let bytesPerFrame = Int(format.channelCount) * MemoryLayout<Int16>.size
        guard enabled, !data.isEmpty, data.count.isMultiple(of: bytesPerFrame),
              let frames = AVAudioFrameCount(exactly: data.count / bytesPerFrame),
              frames <= maxBufferedFrames else { return }
        startEngineIfNeeded()
        // Activation or a route change may have held up this queue.
        guard engine?.isRunning == true,
              ProcessInfo.processInfo.systemUptime - receivedAt < Double(maxBufferedFrames) / format.sampleRate,
              let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames),
              let samples = buffer.floatChannelData else { return }
        if queuedFrames + frames > maxBufferedFrames { resetPlayout() }
        buffer.frameLength = frames
        data.withUnsafeBytes { bytes in
            for index in 0..<Int(frames) {
                let offset = index * bytesPerFrame
                let left = bytes.loadUnaligned(fromByteOffset: offset, as: Int16.self)
                let right = bytes.loadUnaligned(fromByteOffset: offset + MemoryLayout<Int16>.size, as: Int16.self)
                samples[0][index] = Float(left) / 32_768.0
                samples[1][index] = Float(right) / 32_768.0
            }
        }

        let current = generation
        let wasEmpty = queuedFrames == 0
        queuedFrames += frames
        player.scheduleBuffer(buffer, completionCallbackType: .dataRendered) { [weak self] _ in
            guard let self else { return }
            self.queue.async {
                // stop() can also complete buffers from an earlier playback run.
                guard self.generation == current else { return }
                self.queuedFrames -= frames
                if self.queuedFrames == 0 { self.resetPlayout() }
            }
        }
        if !player.isPlaying && queuedFrames >= prebufferFrames {
            player.play()
        } else if wasEmpty && frames < prebufferFrames {
            // A short sound may end before it fills the prebuffer.
            queue.asyncAfter(deadline: .now() + Double(prebufferFrames) / format.sampleRate) { [weak self] in
                guard let self, self.generation == current, self.engine?.isRunning == true,
                      !self.player.isPlaying else { return }
                self.player.play()
            }
        }
    }

    private func resetPlayout() {
        generation &+= 1
        if queuedFrames > 0 || player.isPlaying { player.stop() }
        queuedFrames = 0
    }

    private func startEngineIfNeeded() {
        if engine?.isRunning == true { return }
        if queuedFrames > 0 { resetPlayout() }
        do {
            guard CrossDeskRTCBridge.activatePlaybackAudio() else { return }
            if engine == nil {
                let graph = AVAudioEngine()
                graph.attach(player)
                graph.connect(player, to: graph.mainMixerNode, format: format)
                engine = graph
            }
            try engine?.start()
        } catch {
            // Retry on the next PCM packet when the output route is available.
        }
    }
}

struct SignalServerConfiguration: Equatable {
    let host: String
    let signalPort: Int

    var historyEndpoint: String { CrossDeskRTCBridge.historyEndpoint(host, port: signalPort) }
    var history: ConnectionHistory { ConnectionHistory(endpoint: historyEndpoint) }

    static let official = Self(host: "api.crossdesk.cn", signalPort: 9099)
    private static let customServerKey = "crossdesk.mobile.custom-signal-server"

    static func loadCustom() -> Self? {
        guard let saved = UserDefaults.standard.dictionary(forKey: customServerKey),
              let host = (saved["host"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !host.isEmpty,
              let port = saved["port"] as? Int, (1...65535).contains(port) else { return nil }
        return Self(host: host, signalPort: port)
    }

    static func saveCustom(_ server: Self?) {
        if let server {
            UserDefaults.standard.set(["host": server.host, "port": server.signalPort], forKey: customServerKey)
        } else {
            UserDefaults.standard.removeObject(forKey: customServerKey)
        }
    }
}

struct HardwareKeyMapping: Decodable {
    let profile: String
    let sources, targets: [String]
    let selected, typing, shortcuts: [Int]
    var preset: Int

    static func load(_ profile: String, mac: Bool, swap: Bool = false,
                     op: String = "", index: Int = -1, row: Int = -1) -> HardwareKeyMapping? {
        let request: [String: Any] = ["profile": profile, "mac": mac, "swap": swap,
                                      "op": op, "index": index, "row": row]
        guard let data = try? JSONSerialization.data(withJSONObject: request) else { return nil }
        let result = CrossDeskRTCBridge.keyboardMapping(String(decoding: data, as: UTF8.self))
        return try? JSONDecoder().decode(Self.self, from: Data(result.utf8))
    }
}

final class RemoteSessionModel: NSObject, ObservableObject, CrossDeskRTCBridgeDelegate {
    private let privacyPreferences = PrivacyPreferences()
    @Published private(set) var hasNetworkConsent = PrivacyPreferences().hasNetworkConsent
    @Published private var privacyNotice = PrivacyNoticeState(
        hasNetworkConsent: PrivacyPreferences().hasNetworkConsent
    )
    @Published private(set) var savesConnectionThumbnails = PrivacyPreferences().savesThumbnails
    @Published private(set) var thumbnailCleanupInProgress = false
    @Published private(set) var thumbnailCleanupError: String?
    private var thumbnailGeneration = UUID()

    private static let sessionProxyKey = "crossdesk.mobile.proxy-remote-session"
    @Published private(set) var proxyRemoteSession = UserDefaults.standard.bool(forKey: RemoteSessionModel.sessionProxyKey)
    private static let proxyKey = "crossdesk.mobile.signaling-proxy"
    @Published private(set) var signalingProxy = UserDefaults.standard.string(forKey: RemoteSessionModel.proxyKey) ?? ""
    @Published private(set) var customServer = SignalServerConfiguration.loadCustom()
    @Published private(set) var preferences = MobileSessionPreferences.global
    private var activeProfileKey: String?
    private var lanPreferredActive = false
    private var lanFallbackUsed = false
    private var lanFallbackTarget = ""
    private var lanFallbackPassword = ""
    private var lanFallbackRemember = false
    private var lanFallbackSaved = false
    private var lanFallbackViewOnly = false
    private var lanUserCancelled = false

    func profileKey(for remote: String) -> String? {
        remote.isEmpty ? nil : "crossdesk.mobile.session-profile." + history.account(for: remote)
    }

    func devicePreferences(for key: String?) -> MobileSessionPreferences? {
        guard let key, let data = UserDefaults.standard.data(forKey: key) else { return nil }
        guard var value = try? JSONDecoder().decode(MobileSessionPreferences.self, from: data) else { return nil }
        if value.applyUUMouseMigrationIfNeeded(), let updated = try? JSONEncoder().encode(value) {
            UserDefaults.standard.set(updated, forKey: key)
        }
        return value
    }

    func savePreferences(_ value: MobileSessionPreferences, for key: String?) {
        if let key {
            guard let data = try? JSONEncoder().encode(value) else { return }
            UserDefaults.standard.set(data, forKey: key)
        } else {
            value.saveGlobal()
        }
        if key == activeProfileKey {
            if sessionVisible && value.orientation != preferences.orientation {
                AppOrientation.setSessionOrientation(value.orientation)
            }
            preferences = value
            if isConnected {
                updateAudioPlayback()
                updateClipboardSync()
            }
        } else { objectWillChange.send() }
    }

    func removeDevicePreferences(for key: String) {
        UserDefaults.standard.removeObject(forKey: key)
        objectWillChange.send()
    }

    func editSessionPreferences(_ update: (inout MobileSessionPreferences) -> Void) {
        var value = preferences
        update(&value)
        savePreferences(value, for: activeProfileKey)
    }
    var recommendedVideoQuality: Int {
        let size = UIScreen.main.nativeBounds.size
        return RemoteVideoSettings.recommendation(longEdge: max(size.width, size.height))
    }
    @Published var forceRelay = UserDefaults.standard.bool(forKey: "forceRelay") {
        didSet { UserDefaults.standard.set(forceRelay, forKey: "forceRelay") }
    }
    @Published private(set) var videoSettings = RemoteVideoSettingsState()
    @Published private(set) var displayResolutions = RemoteDisplayResolutionState()
    @Published var privacyScreen = RemotePrivacyScreen() {
        didSet {
            let warning = privacyScreen.sessionWarning(at: privacyClock)
            if warning != lastPrivacyWarning {
                lastPrivacyWarning = warning
                visiblePrivacyWarning = warning
            }
        }
    }
    private var lastPrivacyWarning = ""
    @Published private(set) var visiblePrivacyWarning = ""
    @Published private(set) var privacyClock = ProcessInfo.processInfo.systemUptime
    private var privacyTimer: Timer?
    @Published var remoteID = ""
    @Published var password = ""
    @Published private(set) var signalStatus = NSLocalizedString("等待隐私授权", comment: "")
    @Published private(set) var connectionStatus = NSLocalizedString("未连接", comment: "")
    @Published private(set) var localIdentity = ""
    @Published private(set) var identityStorageWarning: String?
    private var lastIdentityStorageStatus: OSStatus = errSecSuccess
    private var lastSignalStateRaw: Int = -1
    @Published private(set) var isConnecting = false
    @Published private(set) var isConnected = false {
        didSet {
            transfers.pauseSending(!isConnected || viewOnly)
            if oldValue && !isConnected {
                pendingKeymapFetchRequestId = nil
                pendingKeymapFetchAnnounce = false
                pendingKeymapUploadRequestId = nil
                keymapSyncInFlight = false
                floatingToastTask?.cancel()
                floatingToastMessage = nil
                updateClipboardSync()
                cancelWindowsUnlock()
                stopMicrophone()
                audioPlayer.setEnabled(false)
            }
        }
    }
    @Published private(set) var sessionVisible = false
    var canStartConnection: Bool { !isConnecting && !isConnected && !sessionVisible }
    let videoFrames = RemoteVideoFrames()
    @Published private(set) var remoteCursorShape = 0
    @Published private(set) var remoteCursorBitmap: RemoteCursorBitmap?
    @Published private(set) var remoteCursorPosition: CGPoint?
    @Published private(set) var remoteCursorPositionRevision: UInt64 = 0
    @Published private(set) var remoteCursorVisualOffset = CGPoint.zero
    private var networkStatistics = RemoteNetworkStatistics()
    private var videoFrameID: UInt64 = 0
    @Published private(set) var displays: [String] = [NSLocalizedString("显示器 1", comment: "")]
    @Published private(set) var displaySizes: [CGSize] = []
    @Published var selectedDisplay = 0
    @Published private(set) var displayFixed = false
    private var captureEpoch = -1
    @Published var connectViewOnly = false
    @Published var viewOnly = false {
        didSet {
            bridge.viewOnly = viewOnly
            transfers.pauseSending(viewOnly || !isConnected)
            updateClipboardSync()
            if viewOnly {
                remoteFiles.reset()
                stopMicrophone()
                cancelWindowsUnlock()
            }
        }
    }
    @Published private(set) var lockOnDisconnect: Bool?
    @Published private(set) var otherControllersConnected = false
    @Published private(set) var disconnectLockRequest: UInt32 = 0
    @Published var disconnectLockFailed = false
    private var nextLockRequest: UInt32 = 0
    private var lockDeadline = ContinuousClock.now
    private var lockTimeout: Task<Void, Never>?
    @Published private(set) var supportsMicrophone = false
    @Published private(set) var microphoneRequest: UInt32 = 0
    @Published private(set) var microphoneSharing = false
    private var nextMicrophoneRequest: UInt32 = 0
    private var microphoneRestorePending = false
    @Published private(set) var clipboardStatus = ""
    @Published private(set) var receivedClipboard = ""
    @Published private(set) var clipboardSyncEnabled = false
    private var clipboardChange = 0
    private static let remoteClipboardType = "com.chunkdash.crossdesk.remote-clipboard"
    @Published private(set) var keyboardInputStatus = ""
    var nativeTouchEnabled: Bool { !viewOnly && supportsNativeTouch && preferences.nativeTouch }
    @Published private(set) var supportsNativePen = false
    @Published private(set) var supportsNativeTouch = false
    @Published private(set) var supportsRelativeMouse = false
    @Published private(set) var supportsPreciseWheel = false
    @Published private(set) var supportsTextInput = false
    @Published private(set) var prefersImeKeys = false
    @Published private(set) var controlStatus = ""
    let transfers: SessionTransfers
    let remoteFiles: RemoteFiles
    @Published private(set) var history = SignalServerConfiguration.official.history
    @Published private(set) var recentConnections: [RecentConnection] = []
    private var activeHistory: ConnectionHistory?
    private var pendingCaptures: [String: UUID] = [:]
    @Published private(set) var recentConnectionPresence: [String: Bool] = [:]
    @Published private(set) var deviceOfflineAlertVisible = false
    @Published private(set) var connectionFailureMessage: String?
    @Published private(set) var remoteUpdateMessage: String?
    @Published private(set) var remotePlatform: RemoteHostPlatform = .unknown
    @Published private(set) var keyboardProfile = ""
    let floatingKeymap = FloatingKeymapStoreModel()
    @Published var floatingToastMessage: String?
    private var floatingToastTask: Task<Void, Never>?
    private var pendingKeymapFetchRequestId: UInt32?
    private var pendingKeymapFetchAnnounce = false
    private var pendingKeymapUploadRequestId: UInt32?
    @Published private(set) var keymapSyncInFlight = false
    private(set) var mappedTypingKeys = Set<Int>()
    private(set) var mappedShortcuts = Set<Int>()

    func keyboardMappingKey(device: Bool) -> String {
        let prefix = "crossdesk.keyboard.\(remotePlatform.rawValue)"
        return device ? prefix + "/" + history.account(for: activeRemoteID) : prefix
    }

    func reloadKeyboardMapping() {
        let defaults = UserDefaults.standard
        let profile = defaults.string(forKey: keyboardMappingKey(device: true))
            ?? defaults.string(forKey: keyboardMappingKey(device: false)) ?? ""
        guard keyboardProfile != profile else { return }
        let mapping = HardwareKeyMapping.load(profile, mac: remotePlatform == .macos)
        mappedTypingKeys = Set(mapping?.typing ?? [])
        mappedShortcuts = Set(mapping?.shortcuts ?? [])
        keyboardProfile = profile
    }

    @MainActor func showFloatingToast(_ message: String) {
        floatingToastTask?.cancel()
        floatingToastMessage = message
        floatingToastTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 2_400_000_000)
            if !Task.isCancelled { self?.floatingToastMessage = nil }
        }
    }

    private static func vaultErrorMessage(_ code: String, isUpload: Bool) -> String {
        switch code {
        case "too_large":
            return NSLocalizedString(isUpload ? "按键方案过大，电脑端拒绝保存" : "电脑端按键方案过大，拉取失败", comment: "")
        case "invalid_data":
            return NSLocalizedString(isUpload ? "键盘映射格式无效，电脑端未保存" : "电脑端按键数据格式无效", comment: "")
        case "storage_unavailable":
            return NSLocalizedString("电脑端存档读写失败，请检查被控端磁盘与权限", comment: "")
        case "frontend_unavailable":
            return NSLocalizedString("电脑端界面未就绪，请稍后重试", comment: "")
        case "unsupported_op":
            return NSLocalizedString("电脑端版本不支持按键方案同步，请升级被控端", comment: "")
        default:
            return NSLocalizedString(isUpload ? "上传按键方案失败，请重试" : "拉取按键方案失败，请重试", comment: "")
        }
    }

    private static let keymapUploadByteLimit = 56000

    /// 方案 B：把本机按键方案上传到当前连接的电脑被控端存档中转。
    @MainActor func uploadKeymapToRemoteHost() {
        guard hasNetworkConsent, isConnected else {
            showFloatingToast(NSLocalizedString("请先连接到电脑再同步按键方案", comment: ""))
            return
        }
        guard !viewOnly else {
            showFloatingToast("仅观看模式下无法上传按键方案")
            return
        }
        guard !keymapSyncInFlight else {
            showFloatingToast(NSLocalizedString("正在同步按键方案，请稍候", comment: ""))
            return
        }
        let localJSON = CrossDeskKeymapVault.localFloatingKeymapJSON()
        let byteCount = localJSON.utf8.count
        guard byteCount <= Self.keymapUploadByteLimit else {
            showFloatingToast(String(format: NSLocalizedString("按键方案 %1$ld 字节，超过上限 %2$ld 字节，请精简后重试", comment: ""),
                                     byteCount, Self.keymapUploadByteLimit))
            return
        }
        // Only the active platform can be cleared by an empty profile.
        let winProfile: String? = remotePlatform == .windows ? keyboardProfile : nil
        let macProfile: String? = remotePlatform == .macos ? keyboardProfile : nil
        var requestId: UInt32 = 0
        let vault = CrossDeskKeymapVault()
        guard let json = vault.buildPutRequest(keyboardWindows: winProfile, keyboardMacos: macProfile, requestId: &requestId) else {
            showFloatingToast(NSLocalizedString("按键方案格式无效或过大，无法同步", comment: ""))
            return
        }
        pendingKeymapUploadRequestId = requestId
        keymapSyncInFlight = true
        bridge.sendKeymapVaultMessage(json) { [weak self, requestId] sent in
            guard let self, self.pendingKeymapUploadRequestId == requestId else { return }
            if !sent {
                self.pendingKeymapUploadRequestId = nil
                self.keymapSyncInFlight = false
                self.showFloatingToast(NSLocalizedString("发送失败，请重试", comment: ""))
                return
            }
            self.showFloatingToast(NSLocalizedString("正在上传按键方案…", comment: ""))
            Task { @MainActor [weak self] in
                try? await Task.sleep(nanoseconds: 6_000_000_000)
                if let self, self.pendingKeymapUploadRequestId == requestId {
                    self.pendingKeymapUploadRequestId = nil
                    self.keymapSyncInFlight = false
                    self.showFloatingToast(NSLocalizedString("电脑端未确认上传，请确认被控端已升级到 1.8.1", comment: ""))
                }
            }
        }
    }

    /// 方案 B：从当前连接的电脑被控端拉取中转存档。
    @MainActor func fetchKeymapFromRemoteHost(notifyIfEmpty: Bool = true) {
        guard hasNetworkConsent, isConnected else {
            if notifyIfEmpty { showFloatingToast(NSLocalizedString("请先连接到电脑再拉取按键方案", comment: "")) }
            return
        }
        guard !keymapSyncInFlight else {
            if notifyIfEmpty { showFloatingToast(NSLocalizedString("正在同步按键方案，请稍候", comment: "")) }
            return
        }
        var requestId: UInt32 = 0
        let vault = CrossDeskKeymapVault()
        guard let json = vault.buildGetRequest(requestId: &requestId) else {
            if notifyIfEmpty { showFloatingToast("无法生成按键方案拉取请求") }
            return
        }
        pendingKeymapFetchRequestId = requestId
        pendingKeymapFetchAnnounce = notifyIfEmpty
        keymapSyncInFlight = true
        bridge.sendKeymapVaultMessage(json) { [weak self, requestId] sent in
            guard let self, self.pendingKeymapFetchRequestId == requestId else { return }
            if !sent {
                self.pendingKeymapFetchRequestId = nil
                self.pendingKeymapFetchAnnounce = false
                self.keymapSyncInFlight = false
                if notifyIfEmpty {
                    self.showFloatingToast(NSLocalizedString("拉取请求发送失败，请重试", comment: ""))
                }
                return
            }
            if notifyIfEmpty {
                self.showFloatingToast(NSLocalizedString("正在从电脑拉取按键方案…", comment: ""))
            }
            Task { @MainActor [weak self] in
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                if let self, self.pendingKeymapFetchRequestId == requestId {
                    self.pendingKeymapFetchRequestId = nil
                    self.keymapSyncInFlight = false
                    let shouldAnnounce = self.pendingKeymapFetchAnnounce
                    self.pendingKeymapFetchAnnounce = false
                    if shouldAnnounce, self.isConnected {
                        self.showFloatingToast(NSLocalizedString("电脑端未响应，请确认被控端已升级到 1.8.1", comment: ""))
                    }
                }
            }
        }
    }

    @MainActor private func applyKeymapVaultPayload(_ jsonString: String) {
        guard let result = CrossDeskKeymapVault.parseIncomingReplyJSON(jsonString),
              let rawId = result["requestId"] as? NSNumber,
              let ok = result["ok"] as? Bool,
              let error = result["error"] as? String else { return }
        let requestId = rawId.uint32Value

        // 上传回执：只处理本机刚发出的 PUT request_id，只提示结果，绝不覆盖本地设置（修 F1/F7）。
        if let pendingUpload = pendingKeymapUploadRequestId, requestId == pendingUpload {
            pendingKeymapUploadRequestId = nil
            keymapSyncInFlight = false
            if ok {
                showFloatingToast(NSLocalizedString("已上传到电脑中转存档", comment: ""))
            } else {
                showFloatingToast(Self.vaultErrorMessage(error, isUpload: true))
            }
            return
        }

        // 拉取回执：只处理当前挂起的 GET request_id，其他控制端的广播或迟到回包一律忽略（修 F1）。
        guard let pendingFetch = pendingKeymapFetchRequestId, requestId == pendingFetch else { return }
        let notifyIfEmpty = pendingKeymapFetchAnnounce
        pendingKeymapFetchRequestId = nil
        pendingKeymapFetchAnnounce = false
        keymapSyncInFlight = false
        guard ok else {
            showFloatingToast(Self.vaultErrorMessage(error, isUpload: false))
            return
        }

        guard let floatingJSON = result["floatingJSON"] as? String,
              let hasWin = result["hasKeyboardWindows"] as? Bool,
              let kbWin = result["keyboardWindows"] as? String,
              let hasMac = result["hasKeyboardMacos"] as? Bool,
              let kbMac = result["keyboardMacos"] as? String else {
            showFloatingToast("电脑端按键数据格式无效")
            return
        }
        if !floatingJSON.isEmpty {
            guard CrossDeskKeymapVault.setLocalFloatingKeymapJSON(floatingJSON) else {
                showFloatingToast("无法保存拉取的悬浮按键方案")
                return
            }
            floatingKeymap.reloadFromRemoteHost()
        }

        // 键盘映射按平台字段分别处理（修 F5/F6）：显式空串表示清空该平台全局映射并移除当前设备覆盖使其继承全局。
        let defaults = UserDefaults.standard
        if hasWin { defaults.set(kbWin, forKey: "crossdesk.keyboard.windows") }
        if hasMac { defaults.set(kbMac, forKey: "crossdesk.keyboard.macos") }
        if (hasWin && remotePlatform == .windows) || (hasMac && remotePlatform == .macos) {
            defaults.removeObject(forKey: keyboardMappingKey(device: true))
            reloadKeyboardMapping()
        }

        let appliedAny = !floatingJSON.isEmpty || hasWin || hasMac
        guard appliedAny || notifyIfEmpty else { return }
        showFloatingToast(appliedAny
            ? NSLocalizedString("已同步电脑的按键方案", comment: "")
            : NSLocalizedString("电脑端暂无已保存的按键方案", comment: ""))
    }

    @MainActor func rtcBridge(_ bridge: CrossDeskRTCBridge, didReceiveKeymapVault data: Data) {
        guard hasNetworkConsent, isConnected, let json = String(data: data, encoding: .utf8) else { return }
        applyKeymapVaultPayload(json)
    }

    var canSwapCtrlAndCommand: Bool { remotePlatform == .windows || remotePlatform == .linux || remotePlatform == .macos }
    var swapCtrlAndCommand: Bool {
        remotePlatform == .macos ? preferences.swapMacCtrlCmd : canSwapCtrlAndCommand && preferences.swapCtrlAndCommand
    }

    let bridge: CrossDeskRTCBridge
    private let networkPath = NWPathMonitor()
    let pictureInPicture: RemotePictureInPicture
    let announcements = AnnouncementInbox()
    let appUpdates = AppUpdateChecker()
    private var appIsActive = false
    private var signalingResumePending = false
    private let audioPlayer: RemoteAudioPlayer
    private var activeRemoteID = ""
    private var wakeOffer: WakeProfile?
    private var resolutionPreferenceKey = ""
    private(set) var remoteAppVersion = ""
    private var remoteHostInfoReceived = false
    private var remoteVersionCheckAttempted = false
    private var remoteVersionCheckGeneration = UUID()
    private var remoteVersionCheckTask: URLSessionDataTask?
    private static let remoteUpdateNotice = NSLocalizedString("被控端版本过低，请升级到最新版本。", comment: "")
    private var pendingRememberPassword = false
    private var expectedHostKey = ""
    private var verifiedHostKey = ""
    private var usingSavedCredential = false
    struct HostKeyChange: Equatable {
        let target: String
        let expected: String
        let observed: String
    }
    @Published var hostKeyChange: HostKeyChange?
    struct ConnectionPasswordPrompt: Equatable {
        let target: String
        let expectedKey: String
    }
    @Published var requestedPasswordPrompt: ConnectionPasswordPrompt?
    @Published var rejectedPasswordPrompt: ConnectionPasswordPrompt?
    private var connectionRecorded = false
    private var shouldCaptureThumbnail = false
    private var activeDisplayName = ""
    private var remoteServiceAvailable = false
    private var videoWasBackgrounded = false
    private var videoRecoveryTask: Task<Void, Never>?
    private var videoSettingsTimeoutTask: Task<Void, Never>?
    private var displayResolutionTimeoutTask: Task<Void, Never>?
    private var pendingPresenceRemoteID: String?
    private var presenceProbeGeneration: UInt64 = 0
    @Published private(set) var signalConnected = false
    @Published private(set) var signalHasError = false
    private var presenceIsForeground = false
    private var awaitingPresenceSnapshot = true
    private var presenceUpdatedAt: [String: ContinuousClock.Instant] = [:]
    private var lastPresenceRefreshAt: ContinuousClock.Instant?
    private var presenceTimer: Timer?
    private let presenceClock = ContinuousClock()
    private static let presenceRefreshInterval: Duration = .seconds(30)
    private static let presenceMaxAge: Duration = .seconds(60)

    private var bridgeConfiguration: SignalServerConfiguration?

    var hasVideoFrame: Bool { videoFrames.latest != nil }
    var frameSize: CGSize { videoFrames.latest?.encodedSize ?? .zero }

    private func setVideoFrame(_ frame: RemoteVideoFrame?) {
        // The rest of the session UI only depends on availability and geometry.
        if videoFrames.latest?.encodedSize != frame?.encodedSize {
            objectWillChange.send()
        }
        videoFrames.latest = frame
    }

    var displayGeometrySize: CGSize {
        guard displaySizes.indices.contains(selectedDisplay) else {
            return frameSize
        }
        let size = displaySizes[selectedDisplay]
        return size.width > 0 && size.height > 0 ? size : frameSize
    }

    override init() {
        let player = RemoteAudioPlayer()
        audioPlayer = player
        pictureInPicture = RemotePictureInPicture(audioQueue: player.queue)
        let rtc = CrossDeskRTCBridge(audioQueue: player.queue, audioHandler: player.enqueue)
        bridge = rtc
        remoteFiles = RemoteFiles { [weak rtc] request in rtc?.browseFiles(request) }
        transfers = SessionTransfers { [weak rtc] url in rtc?.sendFile(at: url) ?? 0 }
        super.init()
        history = (customServer ?? .official).history
        history.adoptLegacyHistory()
        recentConnections = history.load()
        RecentConnectionStore.removeLegacyThumbnails()
        bridge.delegate = self
        networkPath.pathUpdateHandler = { [weak self] path in
            guard path.status == .satisfied else { return }
            DispatchQueue.main.async { [weak self] in
                self?.verifySignalingIfReachable()
            }
        }
        networkPath.start(queue: DispatchQueue(label: "crossdesk.signaling.path"))
        pictureInPicture.requestFrame = { [weak self] in
            guard let self, self.isConnected else { return }
            self.bridge.requestKeyFrame()
        }
        pictureInPicture.restoreInterface = { [weak self] in
            guard let self, self.isConnected else { return false }
            self.sessionVisible = true
            return true
        }
        pictureInPicture.playbackChanged = { [weak self] playing in
            self?.updateAudioPlayback(playing: playing)
        }
        // PiP may finish closing after the foreground notification.
        pictureInPicture.didStop = { [weak self] in self?.resumeClipboardSync() }
        pictureInPicture.failed = { [weak self] in
            self?.resumeClipboardSync()
            self?.controlStatus = NSLocalizedString("画中画未能开启，请保持应用在前台后重试。", comment: "")
        }
        announcements.send = { [weak bridge] data, requestID in
            bridge?.sendAnnouncementRequest(data, requestID: requestID)
        }
        if !savesConnectionThumbnails { clearConnectionThumbnails() }
        if hasNetworkConsent { configureBridge() }
    }

    deinit {
        networkPath.cancel()
        privacyTimer?.invalidate()
        presenceTimer?.invalidate()
        remoteVersionCheckTask?.cancel()
    }

    var privacyNoticeVisible: Bool { privacyNotice.isVisible }

    private func verifySignalingIfReachable() {
        guard appIsActive, hasNetworkConsent, networkPath.currentPath.status == .satisfied else { return }
        bridge.verifySignaling(afterBackground: signalingResumePending)
        signalingResumePending = false
    }

    func applicationDidBecomeActive() {
        privacyClock = ProcessInfo.processInfo.systemUptime
        privacyScreen.tick(at: privacyClock)
        appIsActive = true
        verifySignalingIfReachable()
        AppOrientation.resume()
        pictureInPicture.didBecomeActive()
        appUpdates.setEnabled(hasNetworkConsent)
        privacyNotice.didBecomeActive(hasNetworkConsent: hasNetworkConsent)
        refreshRecentConnectionPresenceAfterForeground()
        refreshAnnouncements()
        resumeVideoAfterForeground()
        resumeClipboardSync()
    }

    func applicationDidEnterBackground() {
        appIsActive = false
        cancelWindowsUnlock()
        stopMicrophone()
        signalingResumePending = hasNetworkConsent
        appUpdates.setEnabled(false)
        privacyNotice.didEnterBackground()
        suspendVideoForBackground()
        suspendPresenceMonitoring()
    }

    func showPrivacyNotice() {
        privacyNotice.show()
    }

    func dismissPrivacyNotice() {
        privacyNotice.dismiss()
    }

    func acceptNetworkConsent() {
        privacyPreferences.setNetworkConsent(true)
        hasNetworkConsent = true
        appUpdates.setEnabled(appIsActive)
        privacyNotice.dismiss()
        configureBridge()
    }

    func declineNetworkConsent() {
        revokeNetworkConsent()
        privacyNotice.dismiss()
    }

    func revokeNetworkConsent() {
        privacyPreferences.setNetworkConsent(false)
        hasNetworkConsent = false
        signalingResumePending = false
        appUpdates.setEnabled(false)
        signalConnected = false
        stopPresenceMonitoring()
        invalidatePresence()
        resetConnection()
        // disconnect() only closes the remote session. Consent withdrawal must
        // also destroy the persistent signaling peer and its reconnect loop.
        bridge.stopNetworking()
        announcements.reset()
        bridgeConfiguration = nil
        localIdentity = ""
        signalStatus = NSLocalizedString("等待隐私授权", comment: ""); signalHasError = false
        savesConnectionThumbnails = false
        clearConnectionThumbnails()
    }

    func setSavesConnectionThumbnails(_ allowed: Bool) {
        privacyPreferences.setSavesThumbnails(allowed)
        savesConnectionThumbnails = privacyPreferences.savesThumbnails
        if !savesConnectionThumbnails { clearConnectionThumbnails() }
        // Enabling applies on the next connection, never to a frame captured
        // before the user opted in.
    }

    func clearConnectionThumbnails() {
        thumbnailGeneration = UUID()
        shouldCaptureThumbnail = false
        pendingCaptures.removeAll()
        ConnectionHistory.clearThumbnailReferences()
        recentConnections = history.load()
        thumbnailCleanupInProgress = true
        thumbnailCleanupError = nil
        let generation = thumbnailGeneration
        RecentConnectionStore.removeAllThumbnails { [weak self] success in
            guard let self, self.thumbnailGeneration == generation else { return }
            self.thumbnailCleanupInProgress = false
            self.thumbnailCleanupError = success
                ? nil
                : NSLocalizedString("部分预览图未能清除，请重试。", comment: "")
        }
    }

    func copyDiagnostics(lastFailure: Bool) {
        let server = customServer ?? .official
        let report = CrossDeskRTCBridge.diagnosticReport(server.host, port: server.signalPort, lastFailure: lastFailure)
        guard !report.isEmpty else { return }
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        UIPasteboard.general.setItems([["public.utf8-plain-text": "CrossDesk \(version) (iOS)\n" + report]], options: [.localOnly: true])
    }

    func setNetworkSettings(server: SignalServerConfiguration?, proxy: String, full: Bool) {
        let enabled = full && !proxy.isEmpty
        let proxyChanged = proxy != signalingProxy || enabled != proxyRemoteSession
        guard server != customServer || proxyChanged else { return }
        SignalServerConfiguration.saveCustom(server)
        customServer = server
        UserDefaults.standard.set(proxy, forKey: Self.proxyKey)
        UserDefaults.standard.set(enabled, forKey: Self.sessionProxyKey)
        proxyRemoteSession = enabled
        signalingProxy = proxy
        let selected = (server ?? .official).history
        if selected != history || proxyChanged {
            if !canStartConnection { resetConnection() }
            if bridgeConfiguration != nil {
                bridge.stopNetworking()
                bridgeConfiguration = nil
            }
        }
        if selected != history {
            activeHistory = nil
            activeRemoteID = ""
            shouldCaptureThumbnail = false
            pendingRememberPassword = false
            password = ""
            remoteID = ""
            history = selected
            recentConnections = selected.load()
            invalidatePresence()
        }
        configureBridge()
    }

    @discardableResult
    func configureBridge() -> Bool {
        guard hasNetworkConsent else {
            signalStatus = NSLocalizedString("等待隐私授权", comment: ""); signalHasError = false
            return false
        }
        let selected = customServer ?? .official
        // Keep the live peer for equivalent spellings of the same endpoint.
        let configuration = bridgeConfiguration.flatMap {
            $0.historyEndpoint == selected.historyEndpoint ? $0 : nil
        } ?? selected
        if bridgeConfiguration != configuration {
            bridgeConfiguration = configuration
            signalConnected = false
            localIdentity = ""
            announcements.reset()
            signalStatus = NSLocalizedString("正在连接信令服务", comment: ""); signalHasError = false
            stopPresenceMonitoring()
            invalidatePresence()
            cancelPendingPresenceConnection()
        } else if signalConnected {
            signalStatus = NSLocalizedString("已连接服务器", comment: ""); signalHasError = false
        }
        bridge.setVideoAdaptationPolicy(preferences.videoPreference.bridgeValue)
        bridge.configure(withSignalHost: configuration.host,
                         signalPort: configuration.signalPort, proxy: signalingProxy, full: proxyRemoteSession)
        return true
    }

    func connectionTarget(_ input: String) -> String? {
        if input.range(of: "^[0-9]{9}$", options: .regularExpression) != nil { return input }
        if let endpoint = CrossDeskRTCBridge.directEndpoint(input) { return endpoint }
        connectionFailureMessage = NSLocalizedString("请输入设备 ID、IP 或域名", comment: "")
        return nil
    }

    func connect(password: String, rememberPassword: Bool, viewOnly: Bool, saved: Bool = false, replacement: String? = nil) {
        clearLanFallback()
        guard canStartConnection else { return }
        guard let target = connectionTarget(remoteID.trimmingCharacters(in: .whitespacesAndNewlines)) else { return }
        expectedHostKey = replacement ?? recentConnections.first(where: { $0.id == target })?.boundFingerprint ?? ""
        usingSavedCredential = saved
        verifiedHostKey = ""
        hostKeyChange = nil
        rejectedPasswordPrompt = nil
        self.password = password
        pendingRememberPassword = rememberPassword
        self.viewOnly = viewOnly
        connect()
    }

    func connectPreferringLan(target: String, lanEndpoint: String, expectedLanKey: String,
                              password: String, rememberPassword: Bool, viewOnly: Bool, saved: Bool) {
        clearLanFallback()
        guard canStartConnection else { return }
        lanPreferredActive = true
        lanFallbackUsed = false
        lanFallbackTarget = target
        lanFallbackPassword = password
        lanFallbackRemember = rememberPassword
        lanFallbackSaved = saved
        lanFallbackViewOnly = viewOnly
        remoteID = lanEndpoint
        expectedHostKey = expectedLanKey
        usingSavedCredential = saved
        verifiedHostKey = ""
        hostKeyChange = nil
        rejectedPasswordPrompt = nil
        self.password = password
        pendingRememberPassword = rememberPassword
        self.viewOnly = viewOnly
        connect()
    }

    private func clearLanFallback() {
        lanPreferredActive = false
        lanFallbackUsed = false
        lanFallbackTarget = ""
        lanFallbackPassword = ""
        lanFallbackRemember = false
        lanFallbackSaved = false
        lanFallbackViewOnly = false
        lanUserCancelled = false
    }

    private func tryLanFallback(reason: String) -> Bool {
        guard lanPreferredActive, !lanFallbackUsed, !lanUserCancelled,
              !lanFallbackTarget.isEmpty, !isConnected else { return false }
        let fallbackTarget = lanFallbackTarget
        let fallbackPassword = lanFallbackPassword
        let fallbackRemember = lanFallbackRemember
        let fallbackSaved = lanFallbackSaved
        let fallbackViewOnly = lanFallbackViewOnly
        lanPreferredActive = false
        lanFallbackUsed = true
        lanFallbackTarget = ""
        lanFallbackPassword = ""
        lanFallbackRemember = false
        lanFallbackSaved = false
        lanFallbackViewOnly = false
        isConnecting = false
        isConnected = false
        sessionVisible = false
        activeRemoteID = ""
        bridge.disconnect()
        remoteID = fallbackTarget
        expectedHostKey = recentConnections.first(where: { $0.id == fallbackTarget })?.boundFingerprint ?? ""
        usingSavedCredential = fallbackSaved
        verifiedHostKey = ""
        hostKeyChange = nil
        rejectedPasswordPrompt = nil
        password = fallbackPassword
        pendingRememberPassword = fallbackRemember
        viewOnly = fallbackViewOnly
        Task { @MainActor [weak self] in
            self?.showFloatingToast(NSLocalizedString("局域网直连未就绪，已切换远程通道", comment: ""))
        }
        connect()
        return true
    }

    private func connect() {
        guard hasNetworkConsent else {
            showPrivacyNotice()
            return
        }
        connectionFailureMessage = nil
        guard let identifier = connectionTarget(remoteID.trimmingCharacters(in: .whitespacesAndNewlines)) else { return }
        remoteID = identifier
        guard configureBridge() else {
            connectionStatus = signalStatus
            return
        }
        if !password.isEmpty || identifier.contains(":") || isDeviceOnline(identifier) {
            beginRemoteConnection(identifier)
        } else {
            beginPresenceProbe(identifier)
        }
    }

    private func beginRemoteConnection(_ identifier: String) {
        guard let configuration = bridgeConfiguration else { return }
        AppOrientation.endSession()
        transfers.reset()
        networkStatistics = RemoteNetworkStatistics()
        resetRemoteHostInfo()
        cancelVideoRecovery()
        let key = profileKey(for: identifier)
        let device = devicePreferences(for: key)
        activeProfileKey = device == nil ? nil : key
        preferences = device ?? .global
        bridge.setVideoAdaptationPolicy(preferences.videoPreference.bridgeValue)
        resetVideoSettings()
        cancelPresenceProbe()
        activeHistory = history
        activeRemoteID = identifier
        wakeOffer = nil
        microphoneRestorePending = appIsActive && !viewOnly
        resolutionPreferenceKey = RemoteDisplayResolutionStore.key(host: configuration.host,
            port: configuration.signalPort, remoteID: identifier)
        activeDisplayName = ""
        displaySizes = []
        connectionRecorded = false
        shouldCaptureThumbnail = savesConnectionThumbnails
        isConnecting = true
        isConnected = false
        sessionVisible = false
        resetRemoteCursorState()
        connectionStatus = NSLocalizedString("正在准备连接…", comment: "")
        bridge.connect(toRemoteID: identifier, password: password, expectedKey: expectedHostKey, saved: usingSavedCredential,
                       windowsUnlock: pendingRememberPassword && !viewOnly, forceRelay: forceRelay,
                       displayResolutions: RemoteDisplayResolutionStore.message(key: resolutionPreferenceKey))
    }

    private func beginPresenceProbe(_ identifier: String) {
        guard hasNetworkConsent, signalConnected, presenceIsForeground else {
            showDeviceOffline()
            return
        }

        presenceProbeGeneration &+= 1
        let generation = presenceProbeGeneration
        pendingPresenceRemoteID = identifier
        isConnecting = true
        isConnected = false
        sessionVisible = false
        connectionStatus = NSLocalizedString("正在确认设备状态…", comment: "")
        requestPresenceProbe(identifier)

        DispatchQueue.main.asyncAfter(deadline: .now() + 5) { [weak self] in
            guard let self,
                  self.presenceProbeGeneration == generation,
                  self.pendingPresenceRemoteID == identifier else {
                return
            }
            self.cancelPresenceProbe()
            self.refreshRecentConnectionPresence()
            self.showDeviceOffline()
        }
    }

    private func cancelPresenceProbe() {
        presenceProbeGeneration &+= 1
        pendingPresenceRemoteID = nil
    }

    private func cancelPendingPresenceConnection() {
        guard pendingPresenceRemoteID != nil else { return }
        cancelPresenceProbe()
        isConnecting = false
        connectionStatus = NSLocalizedString("未连接", comment: "")
    }

    private func requestPresenceProbe(_ identifier: String) {
        guard hasNetworkConsent, signalConnected, presenceIsForeground else { return }
        // Older servers ignore subscribe=false and replace the watched list.
        var identifiers = recentDeviceIDs
        if !identifiers.contains(identifier) { identifiers.append(identifier) }
        bridge.requestPresence(remoteIDs: identifiers, subscribe: false)
    }

    private func showDeviceOffline() {
        isConnecting = false
        isConnected = false
        sessionVisible = false
        connectionStatus = NSLocalizedString("设备离线", comment: "")
        deviceOfflineAlertVisible = true
    }

    func dismissDeviceOfflineAlert() {
        deviceOfflineAlertVisible = false
    }

    func dismissConnectionFailure() {
        guard connectionFailureMessage != nil else { return }
        connectionFailureMessage = nil
        hostKeyChange = nil
        rejectedPasswordPrompt = nil
    }

    private func finishConnection(withError message: String) {
        // Cleanup may emit Closed. Preserve the terminal reason independently
        // of the progress view and invalidate those callbacks in the bridge.
        resetConnection()
        connectionStatus = message
        connectionFailureMessage = message
    }

    func requestDisconnectLock() {
        guard appIsActive, hasNetworkConsent, isConnected, !viewOnly, lockOnDisconnect == false,
              !otherControllersConnected, disconnectLockRequest == 0 else { return }
        nextLockRequest = nextLockRequest == .max ? 1 : nextLockRequest + 1
        let request = nextLockRequest
        disconnectLockRequest = request
        disconnectLockFailed = false
        lockDeadline = .now + .seconds(10)
        lockTimeout = Task { @MainActor [weak self] in
            do { try await Task.sleep(for: .seconds(10)) } catch { return }
            self?.finishDisconnectLock(request, accepted: false)
        }
        bridge.requestDisconnectLock(request)
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, disconnectLockResult requestID: UInt32, accepted: Bool) {
        finishDisconnectLock(requestID, accepted: accepted)
    }

    private func finishDisconnectLock(_ request: UInt32, accepted: Bool) {
        guard request != 0, disconnectLockRequest == request else { return }
        lockTimeout?.cancel()
        lockTimeout = nil
        disconnectLockRequest = 0
        if accepted && .now < lockDeadline { disconnect() }
        else { disconnectLockFailed = true }
    }

    func disconnect() {
        clearLanFallback()
        lanUserCancelled = true
        resetConnection()
    }

    private func resetConnection() {
        lanPreferredActive = false
        lanFallbackTarget = ""
        lanFallbackPassword = ""
        lanFallbackRemember = false
        lanFallbackSaved = false
        lanFallbackViewOnly = false
        cancelWindowsUnlock()
        windowsUnlockNotice = nil
        pictureInPicture.endSession()
        clipboardStatus = ""
        receivedClipboard = ""
        controlStatus = ""
        transfers.reset()
        resetRemoteHostInfo()
        activeProfileKey = nil
        preferences = .global
        resetVideoSettings()
        connectionFailureMessage = nil
        cancelVideoRecovery()
        let wasCheckingPresence = pendingPresenceRemoteID != nil
        cancelPresenceProbe()
        if wasCheckingPresence {
            refreshRecentConnectionPresence()
        }
        bridge.disconnect()
        isConnecting = false
        isConnected = false
        sessionVisible = false
        setVideoFrame(nil)
        resetRemoteCursorState()
        networkStatistics = RemoteNetworkStatistics()
        displays = [NSLocalizedString("显示器 1", comment: "")]
        displaySizes = []
        cancelTextFocus()
        selectedDisplay = 0
        connectionStatus = NSLocalizedString("未连接", comment: "")
        audioPlayer.endSession()
        AppOrientation.endSession()
        appUpdates.checkIfNeeded()
    }

    func retry() {
        resetRemoteHostInfo()
        cancelVideoRecovery()
        bridge.disconnect()
        connect()
    }

    func dismissRemoteUpdate() {
        remoteUpdateMessage = nil
    }

    private func resetRemoteHostInfo() {
        displayFixed = false
        captureEpoch = -1
        remoteFiles.reset()
        lockTimeout?.cancel()
        lockTimeout = nil
        disconnectLockRequest = 0
        disconnectLockFailed = false
        lockOnDisconnect = nil
        otherControllersConnected = false
        stopMicrophone()
        supportsMicrophone = false
        remoteServiceAvailable = false
        remoteVersionCheckTask?.cancel()
        remoteVersionCheckTask = nil
        remoteVersionCheckGeneration = UUID()
        remoteVersionCheckAttempted = false
        remoteAppVersion = ""
        remotePlatform = .unknown
        keyboardProfile = ""
        mappedTypingKeys.removeAll()
        mappedShortcuts.removeAll()
        supportsNativeTouch = false
        supportsNativePen = false
        supportsRelativeMouse = false
        supportsPreciseWheel = false
        supportsTextInput = false
        prefersImeKeys = false
        keyboardInputStatus = ""
        remoteHostInfoReceived = false
        remoteUpdateMessage = nil
    }

    private func checkRemoteVersionIfNeeded() {
        // 个人定制版不拉取官方 version.crossdesk.cn 版本公告：避免自建/定制被控端被误判为“版本过低”，
        // 同时避免 remoteUpdateMessage 非空时锁死触控与手柄输入。
        remoteUpdateMessage = nil
    }

    @Published private(set) var windowsUnlockPrompt = false
    @Published var windowsUnlockNotice: String?
    private(set) var windowsAllowsBlank = false
    private var windowsTarget = ""
    private var windowsSubmitted = false
    private var windowsFromStore = false
    private static let pendingUnlock = "pending:"
    private var windowsDraft: String?
    var hasWindowsDraft: Bool { windowsDraft != nil }
    var hasBlankWindowsDraft: Bool { windowsDraft == "B" }
    private var windowsToSave: String?
    private var windowsTimeout: Task<Void, Never>?

    private func windowsAccount(_ id: String) -> String {
        "windows-unlock-v1:" + history.account(for: id)
    }

    private var canUnlockWindows: Bool {
        appIsActive && UIApplication.shared.applicationState == .active && hasNetworkConsent &&
            pendingRememberPassword && !viewOnly && activeHistory == history
    }

    func cancelWindowsUnlock() {
        bridge.windowsUnlockPending = false
        windowsTimeout?.cancel()
        windowsTimeout = nil
        windowsUnlockPrompt = false
        windowsTarget = ""
        windowsSubmitted = false
        windowsFromStore = false
        windowsDraft = nil
        windowsToSave = nil
    }

    private func scheduleWindowsTimeout(seconds: UInt64) {
        windowsTimeout?.cancel()
        windowsTimeout = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: seconds * 1_000_000_000)
            guard !Task.isCancelled, let self else { return }
            if self.windowsSubmitted {
                self.windowsUnlockNotice = NSLocalizedString("请在远端登录界面完成解锁。", comment: "")
            }
            self.cancelWindowsUnlock()
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, windowsUnlock state: String,
                   target: String, allowBlank: Bool) {
        guard canUnlockWindows, !target.isEmpty else { cancelWindowsUnlock(); return }
        if state == "offer" {
            windowsTarget = target
            windowsAllowsBlank = allowBlank
            scheduleWindowsTimeout(seconds: 120)
            presentWindowsUnlockIfReady()
            return
        }
        guard target == windowsTarget else { return }
        defer { cancelWindowsUnlock() }
        guard isConnected, windowsSubmitted else { return }
        let account = windowsAccount(activeRemoteID)
        if state == "accepted", let record = windowsToSave {
            if !ConnectionCredentialStore.save(password: record, for: account) {
                windowsUnlockNotice = NSLocalizedString("无法更新本机保存的 Windows 密码。", comment: "")
            }
        } else if state == "accepted", hasWindowsDraft {
            ConnectionCredentialStore.removePassword(for: account)
        } else if state == "rejected" {
            if windowsFromStore { ConnectionCredentialStore.removePassword(for: account) }
            windowsUnlockNotice = NSLocalizedString("Windows 拒绝了账号密码。请关闭此提示，在远端登录界面重试或选择 PIN。", comment: "")
        } else if state == "expired" {
            windowsUnlockNotice = NSLocalizedString("请在远端登录界面完成解锁。", comment: "")
        }
    }

    private func presentWindowsUnlockIfReady() {
        guard isConnected, canUnlockWindows, !windowsTarget.isEmpty,
              !windowsUnlockPrompt, !windowsSubmitted else { return }
        if let record = try? ConnectionCredentialStore.password(for: windowsAccount(activeRemoteID)) {
            let pending = record.hasPrefix(Self.pendingUnlock)
            let prefix = pending ? Self.pendingUnlock : windowsTarget + ":"
            // Strip the ASCII marker as UTF-8, even if the password begins with a combining mark.
            let value = record.utf8.dropFirst(prefix.utf8.count)
            let blank = value.elementsEqual("B".utf8) && windowsAllowsBlank
            if record.hasPrefix(prefix), blank || (value.first == UInt8(ascii: "P") && value.count > 1) {
                if pending {
                    windowsDraft = String(decoding: value, as: UTF8.self)
                } else {
                    windowsFromStore = true
                    submitWindowsUnlock(password: String(decoding: value.dropFirst(), as: UTF8.self),
                                        blank: blank, remember: false)
                    return
                }
            }
        }
        windowsUnlockPrompt = true
    }

    func submitWindowsUnlock(password input: String, blank: Bool, remember: Bool, useDraft: Bool = false) {
        let password: String
        if useDraft {
            guard let windowsDraft, windowsDraft.utf8.first == UInt8(ascii: "P") else { return }
            password = String(decoding: windowsDraft.utf8.dropFirst(), as: UTF8.self)
        } else {
            password = input
        }
        guard canUnlockWindows, isConnected, !windowsSubmitted, !windowsTarget.isEmpty,
              blank == password.isEmpty, !blank || windowsAllowsBlank,
              password.utf8.count <= 1024, !password.contains("\0") else { return }
        windowsUnlockPrompt = false
        windowsSubmitted = true
        if useDraft || (blank && hasBlankWindowsDraft) { windowsFromStore = true }
        bridge.windowsUnlockPending = true
        if remember { windowsToSave = windowsTarget + ":" + (blank ? "B" : "P" + password) }
        scheduleWindowsTimeout(seconds: 35)
        bridge.submitWindowsUnlock(windowsTarget, password: password, blank: blank) { [weak self] sent in
            guard let self, !sent, self.windowsSubmitted else { return }
            self.cancelWindowsUnlock()
            self.windowsUnlockNotice = NSLocalizedString("无法提交 Windows 密码。", comment: "")
        }
    }

    private func credentialAccount(for remoteID: String) -> String {
        let record = recentConnections.first { $0.id == remoteID }
        if let ref = record?.credentialRef {
            return history.account(for: remoteID) + ":domain-v1:" + ref
        }
        if record?.usesLegacyPassword == true {
            return remoteID
        }
        return history.account(for: remoteID)
    }

    func savedCredential(for remoteID: String) -> String? {
        guard let record = recentConnections.first(where: { $0.id == remoteID }),
              record.remembersPassword, !record.savedPasswordRejected else { return nil }
        let value = try? ConnectionCredentialStore.password(for: credentialAccount(for: remoteID))
        guard CrossDeskRTCBridge.isDomainEndpoint(remoteID) else { return value }
        guard record.credentialRef != nil,
              let pin = record.boundFingerprint, let value, value.hasPrefix(pin + ":") else { return nil }
        let password = String(value.dropFirst(65))
        return password.range(of: "^[A-Za-z0-9]{6}$", options: .regularExpression) != nil ? password : nil
    }

    func remembersPassword(for remoteID: String) -> Bool {
        recentConnections.first(where: { $0.remoteID == remoteID })?
            .remembersPassword == true
    }

    func thumbnailImage(for connection: RecentConnection) -> UIImage? {
        guard savesConnectionThumbnails,
              let fileName = connection.thumbnailFileName,
              fileName == history.thumbnailName(for: connection.id) else {
            return nil
        }
        return UIImage(contentsOfFile: RecentConnectionStore.thumbnailURL(fileName: fileName).path)
    }

    func isRecentConnectionOnline(_ connection: RecentConnection) -> Bool {
        isDeviceOnline(connection.remoteID)
    }

    private func isDeviceOnline(_ identifier: String) -> Bool {
        guard hasNetworkConsent, signalConnected, presenceIsForeground, !awaitingPresenceSnapshot,
              recentConnectionPresence[identifier] == true,
              let updatedAt = presenceUpdatedAt[identifier] else { return false }
        return updatedAt.duration(to: presenceClock.now) < Self.presenceMaxAge
    }

    private var recentDeviceIDs: [String] {
        recentConnections.map(\.remoteID).filter { !$0.contains(":") }
    }

    func refreshAfterWake(_ id: String) {
        guard !id.contains(":") else { return }
        recentConnectionPresence[id] = nil
        presenceUpdatedAt[id] = nil
        refreshRecentConnectionPresence()
    }

    private func refreshRecentConnectionPresence() {
        guard hasNetworkConsent, signalConnected, presenceIsForeground else { return }
        lastPresenceRefreshAt = presenceClock.now
        bridge.requestPresence(remoteIDs: recentDeviceIDs,
                               subscribe: true)
    }

    private func invalidatePresence() {
        bridge.invalidatePresence()
        recentConnectionPresence = [:]
        presenceUpdatedAt = [:]
        awaitingPresenceSnapshot = true
        lastPresenceRefreshAt = nil
    }

    private func startPresenceMonitoring() {
        guard hasNetworkConsent, signalConnected, presenceIsForeground, presenceTimer == nil else { return }
        let timer = Timer(timeInterval: 1, repeats: true) { [weak self] _ in
            self?.maintainPresence()
        }
        RunLoop.main.add(timer, forMode: .common)
        presenceTimer = timer
    }

    private func stopPresenceMonitoring() {
        presenceTimer?.invalidate()
        presenceTimer = nil
    }

    private func maintainPresence() {
        guard hasNetworkConsent, signalConnected, presenceIsForeground else { return }
        let now = presenceClock.now
        let expired = presenceUpdatedAt.compactMap { identifier, updatedAt in
            updatedAt.duration(to: now) >= Self.presenceMaxAge ? identifier : nil
        }
        if !expired.isEmpty {
            var updated = recentConnectionPresence
            for identifier in expired {
                updated.removeValue(forKey: identifier)
                presenceUpdatedAt.removeValue(forKey: identifier)
            }
            recentConnectionPresence = updated
        }
        if lastPresenceRefreshAt.map({ $0.duration(to: now) >= Self.presenceRefreshInterval }) ?? true {
            refreshRecentConnectionPresence()
        }
    }

    func suspendPresenceMonitoring() {
        presenceIsForeground = false
        stopPresenceMonitoring()
        invalidatePresence()
        cancelPendingPresenceConnection()
    }

    func suspendVideoForBackground() {
        videoWasBackgrounded = true
        networkStatistics.resetVideo()
        cancelVideoRecovery()
    }

    func resumeVideoAfterForeground() {
        guard videoWasBackgrounded else { return }
        videoWasBackgrounded = false
        guard isConnected, sessionVisible else { return }

        cancelVideoRecovery()
        NSLog("CrossDesk resuming foreground video, requesting key frame")
        bridge.requestKeyFrame()
        scheduleVideoRecovery()
    }

    private func scheduleVideoRecovery() {
        guard videoRecoveryTask == nil, !videoWasBackgrounded else { return }
        videoRecoveryTask = Task { @MainActor [weak self] in
            var delay: UInt64 = 1_000_000_000
            while !Task.isCancelled {
                do {
                    try await Task.sleep(nanoseconds: delay)
                } catch {
                    return
                }
                guard !Task.isCancelled, let self else { return }
                guard self.isConnected, self.sessionVisible, !self.videoWasBackgrounded else {
                    self.videoRecoveryTask = nil
                    return
                }
                self.bridge.requestKeyFrame()
                delay = min(delay * 2, 8_000_000_000)
            }
        }
    }

    private func cancelVideoRecovery() {
        videoRecoveryTask?.cancel()
        videoRecoveryTask = nil
    }

    func refreshRecentConnectionPresenceAfterForeground() {
        presenceIsForeground = true
        invalidatePresence()
        startPresenceMonitoring()
        refreshRecentConnectionPresence()
        if let pendingPresenceRemoteID {
            requestPresenceProbe(pendingPresenceRemoteID)
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didReceiveWakeOffer data: Data) {
        guard activeHistory == history, !activeRemoteID.isEmpty,
              var offer = try? JSONDecoder().decode(WakeProfile.self, from: data) else { return }
        wakeOffer = offer
        guard connectionRecorded, let index = recentConnections.firstIndex(where: { $0.id == activeRemoteID }),
              recentConnections[index].wake?.mac.isEmpty != false else { return }
        offer.proxy = recentConnections[index].wake?.proxy
        recentConnections[index].wake = offer
        history.save(recentConnections)
    }

    func saveWake(_ profile: WakeProfile, for id: String, in scope: ConnectionHistory) -> Bool {
        guard scope == history, let index = recentConnections.firstIndex(where: { $0.id == id }) else { return false }
        var updated = recentConnections
        updated[index].wake = profile
        guard history.save(updated) else { return false }
        recentConnections = updated
        return true
    }

    func editRecentConnection(_ id: String, alias: String? = nil, groups: [String]? = nil) {
        guard let index = recentConnections.firstIndex(where: { $0.id == id }) else { return }
        if let alias {
            recentConnections[index].alias = alias.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        if let groups {
            recentConnections[index].groups = Array(Set(groups)).sorted()
        }
        history.save(recentConnections)
    }

    func editRecentPassword(_ id: String, in scope: ConnectionHistory, lock: Bool,
                            password: String, blank: Bool) -> String? {
        let error = NSLocalizedString("无法保存密码，请检查系统凭据库后重试。", comment: "")
        guard scope == history, let index = recentConnections.firstIndex(where: { $0.id == id }) else {
            return NSLocalizedString("保存失败，请重试", comment: "")
        }
        let device = recentConnections[index]
        if lock {
            guard device.platform == .windows || device.platform == .unknown,
                  !blank || device.platform == .windows, blank == password.isEmpty,
                  password.utf8.count <= 1024, !password.contains("\0") else {
                return NSLocalizedString("无法提交 Windows 密码。", comment: "")
            }
            let account = windowsAccount(id)
            var prefix = Self.pendingUnlock
            do {
                // Only a previously verified Windows account can receive an edit automatically.
                if let previous = try ConnectionCredentialStore.password(for: account), !blank,
                   let match = previous.range(of: "^CrossDesk/WindowsUnlock/viewer/[0-9a-f]{64}:", options: .regularExpression) {
                    prefix = String(previous[match])
                }
            } catch {
                return NSLocalizedString("安全存储不可用，请解锁设备后重试", comment: "")
            }
            let value = prefix + (blank ? "B" : "P" + password)
            return ConnectionCredentialStore.save(password: value, for: account) ? nil : error
        }

        let alphanumeric = password.utf8.allSatisfy { (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) }
        if id.contains(":"), !alphanumeric || password.utf8.count != 6 {
            return NSLocalizedString("访问密码必须为 6 位英文字母或数字，区分大小写。", comment: "")
        }
        guard !blank, alphanumeric, (1...6).contains(password.utf8.count) else {
            return NSLocalizedString("请输入 1–6 位英文字母或数字密码", comment: "")
        }
        var value = password
        if CrossDeskRTCBridge.isDomainEndpoint(id) {
            guard let pin = device.boundFingerprint, let ref = device.credentialRef, !ref.isEmpty else {
                return NSLocalizedString("请先通过此域名连接并勾选「保存密码」，以确认设备身份。", comment: "")
            }
            value = pin + ":" + password
        }
        guard ConnectionCredentialStore.save(password: value, for: credentialAccount(for: id)) else { return error }
        var updated = recentConnections
        updated[index].remembersPassword = true
        updated[index].savedPasswordRejected = false
        guard history.save(updated) else { return error }
        recentConnections = updated
        return nil
    }

    func deleteGroup(_ name: String, in scope: ConnectionHistory) {
        guard scope == history, !name.isEmpty else { return }
        var updated = recentConnections
        for index in updated.indices { updated[index].groups.removeAll { $0 == name } }
        guard history.save(updated) else {
            connectionFailureMessage = NSLocalizedString("保存失败，请重试", comment: "")
            return
        }
        recentConnections = updated
    }

    func removeRecentConnection(_ connection: RecentConnection) {
        let account = credentialAccount(for: connection.id)
        let updated = recentConnections.filter { $0.remoteID != connection.remoteID }
        if connection.credentialRef != nil {
            guard history.save(updated) else { return }
            recentConnections = updated
            if activeRemoteID == connection.id { connectionRecorded = true }
        }
        guard ConnectionCredentialStore.removePassword(for: windowsAccount(connection.id)),
              ConnectionCredentialStore.removePassword(for: account) else {
            connectionFailureMessage = NSLocalizedString("安全存储不可用，请解锁设备后重试", comment: "")
            return
        }
        recentConnections = updated
        if activeRemoteID == connection.id { connectionRecorded = true }
        recentConnectionPresence.removeValue(forKey: connection.remoteID)
        presenceUpdatedAt.removeValue(forKey: connection.remoteID)
        history.save(recentConnections)
        if let key = profileKey(for: connection.id) { removeDevicePreferences(for: key) }
        UserDefaults.standard.removeObject(forKey: history.microphoneKey(for: connection.id))
        pendingCaptures.removeValue(forKey: history.account(for: connection.id))
        if activeRemoteID == connection.id { shouldCaptureThumbnail = false }
        RecentConnectionStore.removeThumbnail(named: history.thumbnailName(for: connection.id))
        refreshRecentConnectionPresence()
    }

    private func recordSuccessfulConnectionIfNeeded() {
        guard activeHistory == history, !connectionRecorded, !activeRemoteID.isEmpty else { return }
        connectionRecorded = true

        let previous = recentConnections.first { $0.remoteID == activeRemoteID }
        let oldAccount = credentialAccount(for: activeRemoteID)
        let domain = CrossDeskRTCBridge.isDomainEndpoint(activeRemoteID)
        let ref = domain && pendingRememberPassword ? UUID().uuidString : nil
        let account = ref.map { history.account(for: activeRemoteID) + ":domain-v1:" + $0 } ?? oldAccount
        let secret = domain ? verifiedHostKey + ":" + password : password
        let remembered = pendingRememberPassword && (!domain || verifiedHostKey.count == 64) &&
            ConnectionCredentialStore.save(password: secret, for: account)
        if domain && pendingRememberPassword && !remembered { return }
        let title = activeDisplayName.isEmpty
            ? (previous?.hostName ?? activeRemoteID)
            : activeDisplayName
        var connection = RecentConnection(
            remoteID: activeRemoteID,
            displayName: title,
            lastConnectedAt: Date(),
            remembersPassword: remembered,
            thumbnailFileName: previous?.thumbnailFileName,
            platform: remoteHostInfoReceived ? remotePlatform : (previous?.platform ?? .unknown),
            alias: previous?.alias ?? "",
            groups: previous?.groups ?? []
        )
        connection.wake = previous?.wake
        if var offer = wakeOffer, connection.wake?.mac.isEmpty != false {
            offer.proxy = connection.wake?.proxy
            connection.wake = offer
        }
        connection.usesLegacyPassword = previous?.usesLegacyPassword
        connection.credentialRef = ref
        connection.fingerprint = domain && remembered ? verifiedHostKey : nil
        var updated = recentConnections.filter { $0.remoteID != activeRemoteID }
        updated.insert(connection, at: 0)
        guard history.save(updated) else {
            if ref != nil { ConnectionCredentialStore.removePassword(for: account) }
            return
        }
        recentConnections = updated
        if !pendingRememberPassword {
            ConnectionCredentialStore.removePassword(for: windowsAccount(activeRemoteID))
        }
        if !pendingRememberPassword || (domain && previous?.credentialRef != nil && account != oldAccount) {
            ConnectionCredentialStore.removePassword(for: oldAccount)
        }
        refreshRecentConnectionPresence()
    }

    private func updateActiveConnectionHostInfo(_ name: String) {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard activeHistory == history, !activeRemoteID.isEmpty else { return }
        if !trimmed.isEmpty { activeDisplayName = trimmed }
        guard let index = recentConnections.firstIndex(where: {
            $0.remoteID == activeRemoteID
        }) else { return }
        recentConnections[index].updateHostInfo(name: trimmed, platform: remotePlatform)
        history.save(recentConnections)
    }

    private func captureRecentThumbnailIfNeeded(_ pixelBuffer: CVPixelBuffer) {
        guard hasNetworkConsent, savesConnectionThumbnails,
              let scope = activeHistory, scope == history, shouldCaptureThumbnail, !activeRemoteID.isEmpty else { return }
        shouldCaptureThumbnail = false
        let identifier = activeRemoteID
        let account = scope.account(for: identifier)
        let token = UUID()
        pendingCaptures[account] = token
        RecentConnectionStore.captureThumbnail(from: pixelBuffer, name: scope.thumbnailName(for: identifier)) { [weak self] name in
            guard let self, self.pendingCaptures[account] == token else { return }
            self.pendingCaptures.removeValue(forKey: account)
            guard let name, self.savesConnectionThumbnails else { return }
            var records = scope.load()
            guard let index = records.firstIndex(where: { $0.id == identifier }) else { return }
            records[index].thumbnailFileName = name
            scope.save(records)
            if self.history == scope { self.recentConnections = records }
        }
    }

    func canSelectDisplay(_ index: Int) -> Bool {
        guard !displayFixed, displays.indices.contains(index), index < 32 else { return false }
        guard remotePlatform == .linux, displaySizes.indices.contains(index) else { return true }
        return displaySizes[index].width > 0 && displaySizes[index].height > 0
    }

    func selectDisplay(_ index: Int) {
        guard canSelectDisplay(index) else { return }
        applyDisplay(index, follow: false)
    }

    private func applyDisplay(_ index: Int, follow: Bool) {
        cancelTextFocus()
        selectedDisplay = index
        networkStatistics.resetVideo()
        setVideoFrame(nil)
        resetRemoteCursorState()
        if follow { bridge.followDisplay(index) }
        else { bridge.switch(toDisplay: index) }
        cancelVideoRecovery()
        if captureEpoch != 0 { scheduleVideoRecovery() }
    }

    var canChangeVideoSettings: Bool {
        isConnected && videoSettings.supported
    }

    var videoSettingsFeedback: String {
        if !canChangeVideoSettings {
            return NSLocalizedString("连接建立后可调整，需被控端支持。", comment: "")
        }
        if videoSettings.failed { return NSLocalizedString("调整失败，请重试。", comment: "") }
        return ""
    }

    func updateVideoSettings(quality: Int? = nil, frameRate: Int? = nil,
                             preference: Int? = nil, maxBitrateBps: Int? = nil) {
        var settings = videoSettings.selection
        if let quality { settings.quality = quality }
        if let frameRate { settings.frameRate = frameRate }
        if let preference { settings.preference = preference }
        if let maxBitrateBps { settings.maxBitrateBps = maxBitrateBps }
        var fields: VideoDefaultFields = []
        if quality != nil { fields.insert(.quality) }
        if frameRate != nil { fields.insert(.frameRate) }
        if preference != nil { fields.insert(.preference) }
        if maxBitrateBps != nil { fields.insert(.maxBitrate) }
        sendVideoSettings(settings, saving: fields)
    }

    func retryVideoSettings() {
        guard videoSettings.failed else { return }
        sendVideoSettings(videoSettings.lastRequested, saving: videoSettings.lastSaveFields)
    }

    private func sendVideoSettings(_ settings: RemoteVideoSettings, saving fields: VideoDefaultFields) {
        guard hasNetworkConsent, canChangeVideoSettings,
              let requestID = videoSettings.begin(settings, saving: fields) else { return }
        videoSettingsTimeoutTask?.cancel()
        bridge.sendVideoSettings(quality: settings.quality,
                                 frameRate: settings.frameRate,
                                 preference: settings.preference,
                                 maxBitrateBps: settings.maxBitrateBps,
                                 requestID: requestID)
        videoSettingsTimeoutTask = Task { @MainActor [weak self] in
            do {
                try await Task.sleep(nanoseconds: 5_000_000_000)
            } catch { return }
            self?.videoSettings.expire(requestID: requestID)
        }
    }

    func updateDisplayResolution(_ resolution: RemoteDisplayResolution, displayID: Int, displayKey: String) {
        guard hasNetworkConsent, isConnected, !viewOnly, selectedDisplay == displayID,
              let display = displayResolutions.display(displayID), display.display_key == displayKey else { return }
        if !displayResolutions.pending, display.current == resolution, display.modes.contains(resolution) {
            RemoteDisplayResolutionStore.remember(display.preference, key: resolutionPreferenceKey)
            return
        }
        guard let request = displayResolutions.begin(displayID: selectedDisplay, resolution: resolution) else { return }
        displayResolutionTimeoutTask?.cancel()
        bridge.sendDisplayResolution(displayID: request.display_id, displayKey: request.display_key,
                                     width: request.width, height: request.height, requestID: request.request_id)
        displayResolutionTimeoutTask = Task { @MainActor [weak self] in
            do { try await Task.sleep(nanoseconds: 10_000_000_000) } catch { return }
            self?.displayResolutions.expire(requestID: request.request_id)
        }
    }

    let editableFieldTapped = PassthroughSubject<Void, Never>()
    private var focusSequence: UInt32 = 0
    private var pendingFocus: UInt32 = 0
    private var focusDeadline: TimeInterval = 0

    func cancelTextFocus() { pendingFocus = 0 }

    func focusRequest(release: Bool) -> UInt32 {
        cancelTextFocus()
        guard release, bridge.supportsTextFocus, preferences.autoKeyboard,
              !preferences.gameMode, !viewOnly, isConnected else { return 0 }
        focusSequence = focusSequence == .max ? 1 : focusSequence + 1
        pendingFocus = focusSequence
        focusDeadline = ProcessInfo.processInfo.systemUptime + 2.3
        return pendingFocus
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, textFocusRequest request: UInt32,
                   display: Int, editable: Bool) {
        guard request != 0, request == pendingFocus else { return }
        cancelTextFocus()
        guard editable, display == selectedDisplay, bridge.supportsTextFocus, isConnected, !viewOnly,
              preferences.autoKeyboard, !preferences.gameMode,
              ProcessInfo.processInfo.systemUptime <= focusDeadline else { return }
        editableFieldTapped.send(())
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didReceiveDisplayResolutions message: Data) {
        // Host information can arrive before the connection-state callback.
        // The bridge already rejects callbacks from previous sessions.
        guard hasNetworkConsent else { return }
        if let confirmed = displayResolutions.receive(message) {
            RemoteDisplayResolutionStore.remember(confirmed, key: resolutionPreferenceKey)
        }
        if !displayResolutions.pending {
            displayResolutionTimeoutTask?.cancel(); displayResolutionTimeoutTask = nil
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didFailDisplayResolutionRequest requestID: UInt32) {
        guard hasNetworkConsent, isConnected else { return }
        displayResolutions.expire(requestID: requestID)
        if !displayResolutions.pending {
            displayResolutionTimeoutTask?.cancel(); displayResolutionTimeoutTask = nil
        }
    }

    private func resetVideoSettings() {
        displayResolutionTimeoutTask?.cancel(); displayResolutionTimeoutTask = nil
        displayResolutions = RemoteDisplayResolutionState()
        privacyTimer?.invalidate(); privacyTimer = nil
        privacyScreen = RemotePrivacyScreen()
        privacyClock = ProcessInfo.processInfo.systemUptime
        videoSettingsTimeoutTask?.cancel()
        videoSettingsTimeoutTask = nil
        videoSettings = RemoteVideoSettingsState(
            preference: preferences.videoPreference.bridgeValue.rawValue, recommended: recommendedVideoQuality,
            savedQuality: preferences.savedVideoQuality, savedRate: preferences.savedVideoRate,
            savedMaxBitrateBps: preferences.savedVideoMaxBitrateBps)
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge,
                   didReceiveVideoSettingsQuality quality: Int,
                   frameRate: Int, preference: Int,
                   maxBitrateBps: Int,
                   requestID: UInt32, accepted: Bool) {
        guard hasNetworkConsent, isConnected else { return }
        let confirmed = RemoteVideoSettings(quality: quality, frameRate: frameRate,
                                            preference: preference, maxBitrateBps: maxBitrateBps)
        let fields = videoSettings.receive(confirmed, requestID: requestID, accepted: accepted)
        if !fields.isEmpty {
            editSessionPreferences { value in
                if fields.contains(.quality) { value.savedVideoQuality = quality }
                if fields.contains(.frameRate) { value.savedVideoRate = frameRate }
                if fields.contains(.maxBitrate) { value.savedVideoMaxBitrateBps = maxBitrateBps }
                if fields.contains(.preference),
                   let policy = VideoAdaptationPolicy.allCases.first(where: { $0.bridgeValue.rawValue == preference }) {
                    value.videoPreference = policy
                }
            }
        }
        if !videoSettings.pending {
            videoSettingsTimeoutTask?.cancel()
            videoSettingsTimeoutTask = nil
        }
    }

    private func resetRemoteCursorState() {
        remoteCursorShape = 0
        remoteCursorBitmap = nil
        remoteCursorPosition = nil
        remoteCursorPositionRevision &+= 1
        remoteCursorVisualOffset = .zero
    }

    private func updateAudioPlayback(playing: Bool? = nil) {
        let playing = playing ?? !pictureInPicture.isPaused
        let listening = hasNetworkConsent && isConnected && preferences.audioEnabled && playing
        audioPlayer.setEnabled(listening)
        if hasNetworkConsent && isConnected { bridge.setAudioEnabled(listening) }
    }

    private var microphoneIdentity: String {
        activeRemoteID.contains(":") ? verifiedHostKey : activeRemoteID
    }

    private func restoreMicrophoneIfReady() {
        guard microphoneRestorePending, isConnected, supportsMicrophone else { return }
        microphoneRestorePending = false
        guard let activeHistory, !microphoneIdentity.isEmpty,
              UserDefaults.standard.string(forKey: activeHistory.microphoneKey(for: activeRemoteID)) == microphoneIdentity,
              AVAudioSession.sharedInstance().recordPermission == .granted else { return }
        startMicrophone()
    }

    private func stopMicrophone() {
        microphoneRestorePending = false
        guard microphoneRequest != 0 else { return }
        microphoneRequest = 0
        microphoneSharing = false
        bridge.setMicrophoneRequest(0, windows: false)
    }

    func toggleMicrophone() {
        if microphoneRequest != 0 {
            stopMicrophone()
            if let activeHistory {
                UserDefaults.standard.removeObject(forKey: activeHistory.microphoneKey(for: activeRemoteID))
            }
            return
        }
        startMicrophone()
    }

    private func startMicrophone() {
        guard microphoneRequest == 0, appIsActive, hasNetworkConsent, isConnected, !viewOnly, supportsMicrophone else { return }
        microphoneRestorePending = false
        nextMicrophoneRequest = nextMicrophoneRequest == .max ? 1 : nextMicrophoneRequest + 1
        let request = nextMicrophoneRequest
        microphoneRequest = request
        controlStatus = ""
        AVAudioSession.sharedInstance().requestRecordPermission { [weak self] granted in
            DispatchQueue.main.async {
                guard let self, self.microphoneRequest == request else { return }
                if granted {
                    self.bridge.setMicrophoneRequest(request, windows: self.remotePlatform == .windows)
                } else {
                    self.stopMicrophone()
                    self.controlStatus = NSLocalizedString("无法使用本机麦克风。请检查默认输入设备和麦克风权限。", comment: "")
                }
            }
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, microphoneRequest request: UInt32,
                   sharing: Bool, error: String) {
        guard request != 0, request == microphoneRequest else { return }
        microphoneSharing = sharing
        if sharing, let activeHistory, !microphoneIdentity.isEmpty {
            UserDefaults.standard.set(microphoneIdentity, forKey: activeHistory.microphoneKey(for: activeRemoteID))
        }
        if !sharing { microphoneRequest = 0 }
        if !error.isEmpty { controlStatus = NSLocalizedString(error, comment: "") }
    }

    func toggleAudio() {
        editSessionPreferences { $0.audioEnabled.toggle() }
        updateAudioPlayback()
    }

    private var canSyncClipboard: Bool {
        appIsActive && UIApplication.shared.applicationState == .active &&
            !pictureInPicture.isRendering && !pictureInPicture.isPaused &&
            hasNetworkConsent && isConnected && sessionVisible && !viewOnly
    }

    func setClipboardSync(_ enabled: Bool) {
        guard isConnected, !viewOnly, !enabled || canSyncClipboard else { return }
        editSessionPreferences { $0.clipboardSync = enabled }
        updateClipboardSync()
    }

    private func resumeClipboardSync() {
        if clipboardSyncEnabled { syncLocalClipboard() }
        else { updateClipboardSync() }
    }

    private func updateClipboardSync() {
        let enabled = isConnected && sessionVisible && !viewOnly && hasNetworkConsent && preferences.clipboardSync
        guard enabled != clipboardSyncEnabled, !enabled || canSyncClipboard else { return }
        clipboardSyncEnabled = enabled
        clipboardStatus = ""
        if enabled {
            // Start with the next copy, including when leaving view-only mode.
            clipboardChange = UIPasteboard.general.changeCount
            NotificationCenter.default.addObserver(self, selector: #selector(clipboardDidChange(_:)),
                                                   name: UIPasteboard.changedNotification, object: UIPasteboard.general)
        } else {
            NotificationCenter.default.removeObserver(self, name: UIPasteboard.changedNotification, object: nil)
        }
    }

    @objc private func clipboardDidChange(_ notification: Notification) {
        syncLocalClipboard()
    }

    // A new local copy takes precedence over an incoming write. Change
    // notifications can be delayed or coalesced, including for our own writes.
    @discardableResult private func syncLocalClipboard() -> Bool {
        guard clipboardSyncEnabled, canSyncClipboard else { return false }
        let board = UIPasteboard.general
        let change = board.changeCount
        let previous = clipboardChange
        guard change != previous else { return false }
        clipboardChange = change
        guard !board.types.contains(Self.remoteClipboardType) else { return false }
        guard board.hasStrings else { return true }
        guard let text = board.string else {
            clipboardStatus = NSLocalizedString("无法访问剪贴板，请重试。", comment: "")
            return true
        }
        // Reading another app's text can wait for the system paste prompt.
        guard clipboardSyncEnabled, clipboardChange == change else { return true }
        guard canSyncClipboard else {
            // If the prompt temporarily deactivated the app, retry on resume.
            clipboardChange = previous
            return true
        }
        guard board.changeCount == change else { return true }
        sendClipboard(text)
        return true
    }

    func localClipboardText() -> String? {
        guard isConnected, !viewOnly else { return nil }
        guard let text = UIPasteboard.general.string, !text.isEmpty else {
            clipboardStatus = NSLocalizedString("剪贴板中没有文本", comment: "")
            return nil
        }
        return text
    }

    func copyReceivedClipboard() {
        guard isConnected, !viewOnly, !receivedClipboard.isEmpty else { return }
        if clipboardSyncEnabled {
            // UIKit may batch change notifications until the next run loop. Mark
            // the item itself so a later user copy of identical text still syncs.
            let board = UIPasteboard.general
            board.setItems([["public.utf8-plain-text": receivedClipboard, Self.remoteClipboardType: Data([1])]],
                           options: [.localOnly: true])
            clipboardChange = board.changeCount
        } else {
            UIPasteboard.general.string = receivedClipboard
        }
        clipboardStatus = NSLocalizedString("已复制远端文本", comment: "")
    }

    func sendClipboard(_ text: String, completion: ((Bool) -> Void)? = nil) {
        guard hasNetworkConsent, isConnected, !viewOnly else {
            completion?(false)
            return
        }
        guard !text.isEmpty else {
            clipboardStatus = NSLocalizedString("剪贴板中没有文本", comment: "")
            completion?(false)
            return
        }
        guard text.utf8.count <= 128 * 1024 else {
            clipboardStatus = NSLocalizedString("剪贴板文本超过 128 KiB", comment: "")
            completion?(false)
            return
        }
        guard !text.utf8.contains(0) else {
            clipboardStatus = NSLocalizedString("指令发送失败，请重试", comment: "")
            completion?(false)
            return
        }
        bridge.sendClipboardText(text) { [weak self] success in
            guard let self, self.isConnected, !self.viewOnly else {
                completion?(false)
                return
            }
            self.clipboardStatus = success ? NSLocalizedString("已发送，请在远端粘贴", comment: "") :
                NSLocalizedString("指令发送失败，请重试", comment: "")
            completion?(success)
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didReceiveFileBrowser event: Data) {
        guard hasNetworkConsent, isConnected, !viewOnly else { return }
        remoteFiles.receive(event)
    }

    func sendFiles(_ urls: [URL], generation: UUID) {
        guard hasNetworkConsent, isConnected, !viewOnly, generation == transfers.generation else { return }
        transfers.enqueue(urls)
    }

    private func startPrivacyMonitoring() {
        guard privacyTimer == nil else { return }
        let timer = Timer(timeInterval: 1, repeats: true) { [weak self] _ in
            guard let self else { return }
            self.privacyClock = ProcessInfo.processInfo.systemUptime
            self.privacyScreen.tick(at: self.privacyClock)
        }
        RunLoop.main.add(timer, forMode: .common)
        privacyTimer = timer
    }

    func lockPrivacyScreen() { sendPrivacyScreen(lock: true) }
    func dismissPrivacyWarning() { visiblePrivacyWarning = "" }
    func togglePrivacyScreen() { sendPrivacyScreen(lock: false) }
    private func sendPrivacyScreen(lock: Bool) {
        guard hasNetworkConsent, isConnected, !viewOnly else { return }
        privacyClock = ProcessInfo.processInfo.systemUptime
        let enable = !privacyScreen.active
        guard let request = privacyScreen.begin(at: privacyClock, lock: lock) else { return }
        bridge.sendPrivacyCommand(enable, lock: lock, blockLocalInput: true, requestID: request)
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didReceivePrivacyStatus data: Data) {
        guard isConnected || isConnecting else { return }
        privacyClock = ProcessInfo.processInfo.systemUptime
        privacyScreen.receive(data, at: privacyClock)
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didSendPrivacyRequest requestID: UInt32, success: Bool) {
        if !success { privacyScreen.failed(request: requestID) }
    }

    func sendSecureAttention() {
        guard hasNetworkConsent, isConnected, !viewOnly, remotePlatform == .windows else { return }
        guard remoteServiceAvailable else {
            controlStatus = NSLocalizedString("Ctrl+Alt+Del 需要远端启用 Windows 系统服务", comment: "")
            return
        }
        bridge.sendSecureAttentionSequence()
        controlStatus = NSLocalizedString("正在发送 Ctrl+Alt+Del…", comment: "")
    }

    /// 锁定远端桌面：Windows Win+L，macOS Ctrl+Cmd+Q，Linux Super+L。
    func lockRemoteScreen() {
        guard hasNetworkConsent, isConnected, !viewOnly, !privacyScreen.unlockNotice else { return }
        switch remotePlatform {
        case .windows:
            sendKeyChord(76, modifiers: [91])
            controlStatus = NSLocalizedString("已发送锁屏快捷键", comment: "")
        case .macos:
            sendKeyChord(81, modifiers: [17, 91])
            controlStatus = NSLocalizedString("已发送锁屏快捷键", comment: "")
        case .linux:
            sendKeyChord(76, modifiers: [91])
            controlStatus = NSLocalizedString("已发送锁屏快捷键", comment: "")
        case .unknown, .ios, .android, .harmonyos:
            controlStatus = NSLocalizedString("当前远端系统暂不支持发送锁屏快捷键", comment: "")
        }
    }

    /// Validate the full edit before deleting anything at the remote caret.
    /// Corrections and dictation revisions share the ordered keyboard stream.
    func sendSystemTextEdit(deleting count: Int, inserting text: String) -> Bool {
        guard hasNetworkConsent, isConnected, !viewOnly, !privacyScreen.unlockNotice else { return false }
        guard (0...16 * 1024).contains(count), text.utf8.count <= 16 * 1024, !text.unicodeScalars.contains(where: { $0.value == 0 }) else {
            keyboardInputStatus = NSLocalizedString("单次输入最多 16 KiB，且不能包含空字符", comment: "")
            return false
        }
        let isASCII = text.unicodeScalars.allSatisfy({
            (0x20...0x7e).contains($0.value) || [9, 10, 13].contains($0.value)
        })
        guard supportsTextInput || isASCII else {
            keyboardInputStatus = NSLocalizedString("被控端不支持直接输入中文，请更新 macOS 被控端；也可先复制文字，通过远控菜单的剪贴板发送后粘贴", comment: "")
            return false
        }
        for _ in 0..<count { sendKeyStroke(0x08) }
        if !text.isEmpty {
            if supportsTextInput {
                bridge.sendCommittedText(text)
            } else {
                bridge.sendText(text.replacingOccurrences(of: "\r\n", with: "\n")
                    .replacingOccurrences(of: "\r", with: "\n"))
            }
        }
        keyboardInputStatus = ""
        return true
    }

    func sendScroll(x: Float, y: Float, delta: RemoteScrollDelta) {
        let invert = delta.vertical && preferences.invertWheel
        bridge.sendScrollX(x, y: y, vertical: delta.vertical,
                           amount: invert ? -delta.amount : delta.amount, precise: delta.precise)
    }

    func sendKeyStroke(_ keyCode: UInt) {
        sendKeyChord(keyCode, modifiers: [])
    }

    func sendKeyChord(_ keyCode: UInt, modifiers: [UInt]) {
        guard hasNetworkConsent, isConnected, !viewOnly, !privacyScreen.unlockNotice else { return }
        bridge.sendKeyChord(keyCode, modifiers: RemoteShortcut.modifierKeys.filter(modifiers.contains).map { NSNumber(value: $0) })
    }

    func showKeyboardCompositionHint() {
        keyboardInputStatus = NSLocalizedString("请先选词或取消组词", comment: "")
    }

    func clearKeyboardInputStatus() { keyboardInputStatus = "" }

    func sendShortcut(_ item: RemoteShortcut) {
        guard hasNetworkConsent, isConnected, !viewOnly, !privacyScreen.unlockNotice,
              item.platform == remotePlatform.rawValue else { return }
        keyboardInputStatus = ""
        if item.service {
            sendSecureAttention()
            keyboardInputStatus = controlStatus
        } else {
            sendKeyChord(item.key, modifiers: item.modifiers)
        }
    }

    func sendKeyState(_ keyCode: UInt, isDown: Bool) {
        guard hasNetworkConsent, isConnected, !viewOnly || !isDown else { return }
        bridge.sendWindowsKeyCode(keyCode, isDown: isDown, profile: keyboardProfile, swap: swapCtrlAndCommand)
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didChangeIdentityStorageError hasError: Bool) {
        if !hasError {
            lastIdentityStorageStatus = errSecSuccess
            identityStorageWarning = nil
        } else {
            let base = NSLocalizedString("本机登录凭据暂时无法安全存取。请解锁设备后，在设置中点击“应用”重试。", comment: "")
            identityStorageWarning = lastIdentityStorageStatus != errSecSuccess
                ? "\(base) (\(lastIdentityStorageStatus))"
                : base
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didChangeIdentityStorageStatus status: OSStatus) {
        lastIdentityStorageStatus = status
        if status != errSecSuccess {
            let warningBase = NSLocalizedString("本机登录凭据暂时无法安全存取。请解锁设备后，在设置中点击“应用”重试。", comment: "")
            identityStorageWarning = "\(warningBase) (\(status))"
            if lastSignalStateRaw == 7 {
                let signalBase = NSLocalizedString("无法访问本机登录凭据，请解锁后重试", comment: "")
                signalStatus = "\(signalBase) (\(status))"
            }
        } else {
            identityStorageWarning = nil
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge,
                   didChange state: CrossDeskSignalState) {
        guard hasNetworkConsent else { return }
        lastSignalStateRaw = state.rawValue
        signalConnected = state.rawValue == 1
        announcements.setConnected(signalConnected)
        invalidatePresence()
        switch state.rawValue {
        case 0: signalStatus = NSLocalizedString("正在连接信令服务", comment: ""); signalHasError = false
        case 1: signalStatus = NSLocalizedString("已连接服务器", comment: ""); signalHasError = false
        case 2: signalStatus = NSLocalizedString("信令连接失败", comment: ""); signalHasError = true
        case 3: signalStatus = NSLocalizedString("信令连接已关闭", comment: ""); signalHasError = true
        case 4: signalStatus = NSLocalizedString("信令服务重连中", comment: ""); signalHasError = false
        case 5: signalStatus = NSLocalizedString("信令服务器已关闭连接", comment: ""); signalHasError = true
        case 6: signalStatus = NSLocalizedString("TLS 证书校验失败", comment: ""); signalHasError = true
        case 7:
            let base = NSLocalizedString("无法访问本机登录凭据，请解锁后重试", comment: "")
            signalStatus = lastIdentityStorageStatus != errSecSuccess ? "\(base) (\(lastIdentityStorageStatus))" : base
            signalHasError = true
        case CrossDeskSignalState.serverRestarting.rawValue: signalStatus = NSLocalizedString("服务器升级中", comment: ""); signalHasError = false
        default: signalStatus = NSLocalizedString("未知信令状态", comment: ""); signalHasError = true
        }
        if signalConnected {
            startPresenceMonitoring()
            refreshRecentConnectionPresence()
            if let pendingPresenceRemoteID {
                requestPresenceProbe(pendingPresenceRemoteID)
            }
        } else {
            stopPresenceMonitoring()
            cancelPendingPresenceConnection()
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, joinDelivery status: String, remoteID: String) {
        guard isConnecting, remoteID == activeRemoteID else { return }
        if status == "unresponsive" {
            finishConnection(withError: NSLocalizedString("对端未响应，请确认设备在线后重试。", comment: ""))
        } else {
            connectionStatus = status == "checking" ? NSLocalizedString("正在确认设备状态…", comment: "")
                : NSLocalizedString("正在建立远程连接", comment: "")
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge,
                   didChange state: CrossDeskConnectionState,
                   remoteID: String, detail: String) {
        guard isConnecting || isConnected || sessionVisible,
              remoteID.isEmpty || remoteID == activeRemoteID else {
            return
        }
        isConnected = state.rawValue == 1
        if !isConnected {
            cancelVideoRecovery()
        }
        isConnecting = [0, 2].contains(state.rawValue)
        switch state.rawValue {
        case 0: connectionStatus = NSLocalizedString("正在建立远程连接", comment: "")
        case 1:
            let usedPreferredLan = lanPreferredActive
            let savedOrigin = lanFallbackTarget
            clearLanFallback()
            verifiedHostKey = detail
            connectionStatus = NSLocalizedString("已连接", comment: "")
            startPrivacyMonitoring()
            sessionVisible = true
            if usedPreferredLan {
                Task { @MainActor [weak self] in
                    self?.showFloatingToast(NSLocalizedString("已优选局域网直连", comment: ""))
                }
                if !savedOrigin.isEmpty {
                    // 不抹除或重复覆盖原 9 位 ID 历史条目。
                    connectionRecorded = true
                }
            }
            if !hasVideoFrame { scheduleVideoRecovery() }
            pictureInPicture.beginSession()
            updateClipboardSync()
            if videoSettings.requestID == 0 { updateVideoSettings() }
            checkRemoteVersionIfNeeded()
            recordSuccessfulConnectionIfNeeded()
            restoreMicrophoneIfReady()
            presentWindowsUnlockIfReady()
            updateAudioPlayback()
            AppOrientation.setSessionOrientation(preferences.orientation)
        case 2: connectionStatus = NSLocalizedString("正在收集 ICE 候选", comment: "")
        case 3:
            if tryLanFallback(reason: "disconnected") { return }
            finishConnection(withError: NSLocalizedString("网络连接已中断，请重新连接。", comment: ""))
        case 4:
            if detail.hasPrefix("HostKeyChanged:") {
                let originTarget = lanPreferredActive && !lanFallbackTarget.isEmpty ? lanFallbackTarget : activeRemoteID
                clearLanFallback()
                let key = String(detail.dropFirst(15))
                let change = HostKeyChange(target: originTarget, expected: expectedHostKey, observed: key)
                finishConnection(withError: NSLocalizedString("设备身份已变化。核对以下公钥指纹后，重新输入密码。", comment: "") + "\n" + expectedHostKey + "\n↓\n" + key)
                hostKeyChange = change
                return
            }
            if tryLanFallback(reason: detail) { return }
            if !detail.isEmpty {
                let lines = detail.components(separatedBy: "\n").map { NSLocalizedString($0, comment: "") }
                finishConnection(withError: lines.joined(separator: "\n"))
                return
            }
            let message = activeRemoteID.contains(":") ? NSLocalizedString("IP 直连失败，请检查电脑的直连地址和网络。", comment: "") :
                NSLocalizedString("P2P/TURN 建链失败，请检查网络后重试。", comment: "")
            finishConnection(withError: message)
        case 9:
            if tryLanFallback(reason: "proxy") { return }
            finishConnection(withError: NSLocalizedString("无法通过代理取得中继地址", comment: ""))
        case 5:
            if tryLanFallback(reason: "closed") { return }
            finishConnection(withError: NSLocalizedString("远程连接已结束。", comment: ""))
        case 6:
            let originTarget = lanPreferredActive && !lanFallbackTarget.isEmpty ? lanFallbackTarget : activeRemoteID
            clearLanFallback()
            let target = originTarget
            let retry = ConnectionPasswordPrompt(target: target, expectedKey: expectedHostKey)
            if usingSavedCredential, activeHistory == history,
               let index = recentConnections.firstIndex(where: { $0.id == target }) {
                recentConnections[index].savedPasswordRejected = true
                history.save(recentConnections)
            }
            finishConnection(withError: NSLocalizedString("访问密码错误，请重新输入。", comment: ""))
            rejectedPasswordPrompt = retry
        case 7:
            if !remoteID.isEmpty {
                recentConnectionPresence[remoteID] = false
                presenceUpdatedAt.removeValue(forKey: remoteID)
            }
            finishConnection(withError: NSLocalizedString("远程设备 ID 不存在，请检查设备 ID。", comment: ""))
        case 8:
            if !remoteID.isEmpty {
                recentConnectionPresence[remoteID] = false
                presenceUpdatedAt.removeValue(forKey: remoteID)
            }
            finishConnection(withError: NSLocalizedString("远程设备当前不可用，请稍后重试。", comment: ""))
        default: connectionStatus = NSLocalizedString("未知连接状态", comment: "")
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didProvisionIdentity identity: String) {
        guard hasNetworkConsent else { return }
        localIdentity = identity.split(separator: "@").first.map(String.init) ?? identity
        if let configuration = bridgeConfiguration {
            announcements.configure(host: configuration.host, port: configuration.signalPort,
                                    deviceID: localIdentity)
        }
        refreshRecentConnectionPresence()
        if let pendingPresenceRemoteID {
            requestPresenceProbe(pendingPresenceRemoteID)
        }
    }

    var announcementsConnected: Bool { hasNetworkConsent && signalConnected }

    func refreshAnnouncements() {
        guard announcementsConnected else { return }
        announcements.refresh()
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didReceiveAnnouncementMessage message: Data) {
        guard announcementsConnected else { return }
        let object = (try? JSONSerialization.jsonObject(with: message)) as? [String: Any]
        if object?["type"] as? String == "announcements_changed" {
            announcements.catalogChanged(resetPages: object?["reset_pages"] as? Bool == true)
        } else {
            announcements.receive(message)
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didFailAnnouncementRequest requestID: String) {
        guard hasNetworkConsent else { return }
        announcements.failed(requestID: requestID)
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge,
                   didReceivePresence presence: [String: NSNumber],
                   snapshot: Bool) {
        guard hasNetworkConsent, signalConnected, presenceIsForeground,
              snapshot || !awaitingPresenceSnapshot else { return }
        var updated = snapshot ? [:] : recentConnectionPresence
        if snapshot {
            presenceUpdatedAt = [:]
            awaitingPresenceSnapshot = false
        }
        let now = presenceClock.now
        let watched = Set(recentDeviceIDs)
        for (remoteID, online) in presence
            where watched.contains(remoteID) || pendingPresenceRemoteID == remoteID {
            updated[remoteID] = online.boolValue
            presenceUpdatedAt[remoteID] = now
        }
        recentConnectionPresence = updated

        guard let pendingRemoteID = pendingPresenceRemoteID,
              let online = presence[pendingRemoteID]?.boolValue else {
            return
        }
        cancelPresenceProbe()
        refreshRecentConnectionPresence()
        if online {
            beginRemoteConnection(pendingRemoteID)
        } else {
            showDeviceOffline()
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge,
                   didReceive pixelBuffer: CVPixelBuffer,
                   width: Int,
                   height: Int,
                   captureUptime: TimeInterval) {
        guard hasNetworkConsent, isConnected else { return }
        if videoWasBackgrounded {
            // Feed PiP directly, without publishing background SwiftUI updates.
            if pictureInPicture.display(pixelBuffer) {
                videoFrameID &+= 1
                networkStatistics.recordSubmittedFrame(id: videoFrameID, captureUptime: captureUptime,
                                                       at: ProcessInfo.processInfo.systemUptime)
            }
            return
        }
        cancelVideoRecovery()
        videoFrameID &+= 1
        setVideoFrame(RemoteVideoFrame(
            pixelBuffer: pixelBuffer,
            encodedSize: CGSize(width: width, height: height),
            id: videoFrameID,
            captureUptime: captureUptime
        ))
        captureRecentThumbnailIfNeeded(pixelBuffer)
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge,
                   didReceiveHostName hostName: String,
                   appVersion: String,
                   platform: String,
                   displayNames remoteDisplayNames: [String],
                   displaySizes remoteDisplaySizes: [NSValue],
                   activeDisplay: Int, displayFixed: Bool, captureEpoch: Int,
                   supportsVideoSettings: Bool, supportsHighFrameRate: Bool,
                   supportsTextInput: Bool, prefersImeKeys: NSNumber?,
                   supportsRelativeMouse: Bool, supportsPreciseWheel: Bool, supportsNativeTouch: Bool,
                   supportsNativePen: Bool, supportsMicrophone: Bool, lockOnDisconnect: NSNumber?,
                   otherControllersConnected: Bool) {
        self.lockOnDisconnect = lockOnDisconnect?.boolValue
        self.otherControllersConnected = otherControllersConnected
        self.supportsMicrophone = supportsMicrophone
        if !supportsMicrophone && microphoneRequest != 0 { stopMicrophone() }
        self.supportsNativePen = supportsNativePen
        self.supportsNativeTouch = supportsNativeTouch
        self.supportsRelativeMouse = supportsRelativeMouse
        self.supportsPreciseWheel = supportsPreciseWheel
        self.supportsTextInput = supportsTextInput
        let previouslySupported = videoSettings.supported
        videoSettings.setSupported(supportsVideoSettings, highFrameRate: supportsHighFrameRate)
        if !supportsVideoSettings {
            videoSettingsTimeoutTask?.cancel()
            videoSettingsTimeoutTask = nil
        } else if !previouslySupported {
            updateVideoSettings()
        }
        let firstHostInfo = !remoteHostInfoReceived
        remoteHostInfoReceived = true
        // The initial audio request can precede host admission.
        updateAudioPlayback()
        remoteAppVersion = appVersion
        remotePlatform = RemoteHostPlatform(rawValue: platform) ?? .unknown
        restoreMicrophoneIfReady()
        reloadKeyboardMapping()
        self.prefersImeKeys = remotePlatform == .windows ||
            (remotePlatform == .macos && (prefersImeKeys?.boolValue ?? true))
        checkRemoteVersionIfNeeded()
        updateActiveConnectionHostInfo(hostName)
        let names = remoteDisplayNames.enumerated().map { index, displayName in
            let name = displayName.trimmingCharacters(in: .whitespacesAndNewlines)
            return name.isEmpty ? String(format: NSLocalizedString("显示器 %1$@", comment: ""), String(describing: index + 1)) : name
        }
        // A Mac also sends host information on input method changes.
        // Keep the current video stream when the displays have not changed.
        let sizes = remoteDisplaySizes.map(\.cgSizeValue)
        let changed = firstHostInfo || names != displays || sizes != displaySizes
        let newCapture = self.captureEpoch != captureEpoch
        self.captureEpoch = captureEpoch
        self.displayFixed = displayFixed
        if !names.isEmpty && changed {
            displays = names
            displaySizes = sizes
        }
        if names.indices.contains(activeDisplay), activeDisplay < 32 {
            if activeDisplay != selectedDisplay || newCapture {
                applyDisplay(activeDisplay, follow: true)
            }
        } else if !names.isEmpty && changed {
            let index = min(selectedDisplay, names.count - 1)
            if canSelectDisplay(index) { selectDisplay(index) }
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge,
                   didReceiveCursorShape shape: Int,
                   bitmap: UIImage?,
                   hotspot: CGPoint,
                   positionUpdate: Bool,
                   positionValid: Bool,
                   x: Float,
                   y: Float,
                   visualOffsetX: Float,
                   visualOffsetY: Float,
                   display displayIndex: Int) {
        if remoteCursorShape != shape { remoteCursorShape = shape }
        if remoteCursorBitmap?.image !== bitmap {
            remoteCursorBitmap = bitmap.map { RemoteCursorBitmap(image: $0, hotspot: hotspot) }
        }
        remoteCursorVisualOffset = CGPoint(x: CGFloat(visualOffsetX),
                                           y: CGFloat(visualOffsetY))
        if positionUpdate {
            if positionValid, displayIndex == selectedDisplay {
                remoteCursorPosition = CGPoint(
                    x: CGFloat(min(max(x, 0), 1)),
                    y: CGFloat(min(max(y, 0), 1))
                )
            } else {
                remoteCursorPosition = nil
            }
            remoteCursorPositionRevision &+= 1
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didReceiveClipboardText text: String) {
        guard hasNetworkConsent, isConnected, !viewOnly else { return }
        receivedClipboard = text
        clipboardStatus = NSLocalizedString("已接收远端剪贴板", comment: "")
        if clipboardSyncEnabled, canSyncClipboard, !syncLocalClipboard() {
            copyReceivedClipboard()
        }
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didReceiveServiceAvailable available: Bool,
                   interactiveStage stage: String) {
        guard hasNetworkConsent, isConnecting || isConnected else { return }
        remoteServiceAvailable = available
        privacyScreen.setInteractiveStage(stage)
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge, didSendSecureAttention success: Bool) {
        guard hasNetworkConsent, isConnected else { return }
        controlStatus = success ? NSLocalizedString("已发送 Ctrl+Alt+Del", comment: "") : NSLocalizedString("指令发送失败，请重试", comment: "")
        keyboardInputStatus = controlStatus
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge,
                   didUpdateFile id: UInt32, name: String, progress: Double,
                   sending: Bool, completedURL: URL?) {
        guard hasNetworkConsent, isConnected || sessionVisible else { return }
        transfers.update(id: id, name: name, progress: progress, sending: sending, url: completedURL)
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge,
                   didUpdateRemoteVideoEncoder encoder: String, captureMethod: String) {
        guard hasNetworkConsent, isConnected else { return }
        networkStatistics.receiveVideoStatus(encoder: encoder, captureMethod: captureMethod)
    }

    func rtcBridge(_ bridge: CrossDeskRTCBridge,
                   didUpdateNetworkStats stats: CrossDeskNetworkStats,
                   localDecoder: String, localEndpoint: String, remoteEndpoint: String) {
        guard hasNetworkConsent, isConnected else { return }
        func traffic(_ value: CrossDeskTrafficStats) -> RemoteTrafficStatistics {
            RemoteTrafficStatistics(inboundBitrate: value.inboundBitrate,
                                    outboundBitrate: value.outboundBitrate,
                                    lossRate: value.lossRate)
        }
        let mode: RemoteNetworkReport.Mode
        switch stats.traversalMode {
        case .direct: mode = .direct
        case .relay: mode = .relay
        default: mode = .unknown
        }
        networkStatistics.receive(RemoteNetworkReport(
            video: traffic(stats.video), audio: traffic(stats.audio),
            data: traffic(stats.data), total: traffic(stats.total), mode: mode,
            srtpActive: stats.srtpActive.boolValue, rttMilliseconds: stats.rttMilliseconds,
            localVideoDecoder: localDecoder, localEndpoint: localEndpoint, remoteEndpoint: remoteEndpoint,
            relayProtocol: withUnsafeBytes(of: stats.relayProtocol) {
                String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self)
            }
        ), at: ProcessInfo.processInfo.systemUptime)
    }

    // Called after the exact frame enters AVSampleBufferDisplayLayer. Keep this
    // accumulator unpublished: submitting pixels occurs during a SwiftUI update.
    func recordVideoFrameSubmission(id: UInt64, captureUptime: TimeInterval) {
        guard isConnected, !videoWasBackgrounded, id == videoFrames.latest?.id else { return }
        networkStatistics.recordSubmittedFrame(id: id, captureUptime: captureUptime,
                                               at: ProcessInfo.processInfo.systemUptime)
    }

    var networkSnapshot: RemoteNetworkSnapshot {
        guard isConnected else { return RemoteNetworkSnapshot() }
        return networkStatistics.displaySnapshot(at: ProcessInfo.processInfo.systemUptime)
    }

    var videoStatus: String {
        return isConnected ? NSLocalizedString("正在取回远程画面…", comment: "") : NSLocalizedString("等待连接", comment: "")
    }
}

// MARK: - 局域网 Bonjour 自动发现（_crossdesk._tcp）

struct LanDiscoveredDevice: Identifiable, Equatable {
    let id: String
    let hostName: String
    let platform: RemoteHostPlatform
    let fingerprint: String
    let deviceIdHash: String
    let version: String
    let host: String
    let port: UInt16

    var isIPv4: Bool { !host.contains(":") }

    var endpoint: String {
        if host.contains(":") && !host.hasPrefix("[") {
            return "[\(host)]:\(port)"
        }
        return "\(host):\(port)"
    }
}

@MainActor
final class LanDeviceDiscovery: ObservableObject {
    @Published private(set) var devices: [LanDiscoveredDevice] = []
    @Published private(set) var isScanning = false

    private static let serviceType = "_crossdesk._tcp"
    private static let resolveTimeoutNanoseconds: UInt64 = 3_000_000_000

    private let queue = DispatchQueue(label: "com.crossdesk.lan-discovery", qos: .utility)
    private var browser: NWBrowser?
    private var generation: UInt64 = 0
    private var serviceRecords: [String: ServiceMeta] = [:]
    private var resolvedByService: [String: LanDiscoveredDevice] = [:]
    private var pendingConnections: [String: NWConnection] = [:]
    private var resolveTokens: [String: UUID] = [:]
    private var timeoutTasks: [String: Task<Void, Never>] = [:]

    private struct ServiceMeta: Equatable {
        let fallbackName: String
        let hostName: String
        let platform: RemoteHostPlatform
        let fingerprint: String
        let deviceIdHash: String
        let version: String
    }

    static func sha256Prefix16(_ text: String) -> String {
        guard !text.isEmpty else { return "" }
        let digest = SHA256.hash(data: Data(text.utf8))
        return digest.prefix(8).map { String(format: "%02x", $0) }.joined()
    }

    func match(deviceID: String) -> LanDiscoveredDevice? {
        guard deviceID.range(of: "^[0-9]{9}$", options: .regularExpression) != nil else { return nil }
        let hash = Self.sha256Prefix16(deviceID)
        guard !hash.isEmpty else { return nil }
        return devices.first { $0.deviceIdHash.lowercased() == hash }
    }

    func match(recent: RecentConnection) -> LanDiscoveredDevice? {
        if recent.remoteID.range(of: "^[0-9]{9}$", options: .regularExpression) != nil {
            return match(deviceID: recent.remoteID)
        }
        if recent.remoteID.contains(":") {
            if let fp = recent.boundFingerprint, fp.count >= 16 {
                let prefix = String(fp.prefix(16)).lowercased()
                if let found = devices.first(where: { $0.fingerprint.lowercased() == prefix }) {
                    return found
                }
            }
            return devices.first { $0.endpoint.caseInsensitiveCompare(recent.remoteID) == .orderedSame }
        }
        return nil
    }

    func start() {
        guard browser == nil else { return }
        generation &+= 1
        let currentGen = generation
        isScanning = true

        let parameters = NWParameters.tcp
        parameters.includePeerToPeer = true
        let descriptor = NWBrowser.Descriptor.bonjourWithTXTRecord(type: Self.serviceType, domain: nil)
        let newBrowser = NWBrowser(for: descriptor, using: parameters)

        newBrowser.stateUpdateHandler = { [weak self] state in
            Task { @MainActor [weak self] in
                guard let self, self.generation == currentGen else { return }
                switch state {
                case .ready:
                    self.isScanning = true
                case .failed, .cancelled:
                    self.isScanning = false
                    if case .failed = state {
                        self.stop()
                    }
                default:
                    break
                }
            }
        }

        newBrowser.browseResultsChangedHandler = { [weak self] results, _ in
            Task { @MainActor [weak self] in
                guard let self, self.generation == currentGen else { return }
                self.handleResults(results, generation: currentGen)
            }
        }

        browser = newBrowser
        newBrowser.start(queue: queue)
    }

    deinit {
        browser?.stateUpdateHandler = nil
        browser?.browseResultsChangedHandler = nil
        browser?.cancel()
        for task in timeoutTasks.values { task.cancel() }
        for connection in pendingConnections.values {
            connection.stateUpdateHandler = nil
            connection.cancel()
        }
    }

    func stop() {
        generation &+= 1
        if let activeBrowser = browser {
            activeBrowser.stateUpdateHandler = nil
            activeBrowser.browseResultsChangedHandler = nil
            activeBrowser.cancel()
            browser = nil
        }
        for task in timeoutTasks.values { task.cancel() }
        timeoutTasks.removeAll()
        for connection in pendingConnections.values {
            connection.stateUpdateHandler = nil
            connection.cancel()
        }
        pendingConnections.removeAll()
        resolveTokens.removeAll()
        serviceRecords.removeAll()
        resolvedByService.removeAll()
        isScanning = false
    }

    func refresh() {
        stop()
        devices = []
        start()
    }

    private func handleResults(_ results: Set<NWBrowser.Result>, generation currentGen: UInt64) {
        var liveKeys: Set<String> = []

        for result in results {
            guard case .service(let name, _, _, _) = result.endpoint else { continue }
            let key = serviceKey(for: result.endpoint)
            liveKeys.insert(key)

            let meta = parseMetadata(result.metadata, fallbackName: name)
            let previousMeta = serviceRecords[key]
            serviceRecords[key] = meta

            if resolvedByService[key] != nil, previousMeta == meta {
                continue
            }

            if let existing = resolvedByService[key], previousMeta != meta {
                resolvedByService[key] = LanDiscoveredDevice(
                    id: meta.fingerprint.isEmpty ? existing.endpoint : meta.fingerprint.lowercased(),
                    hostName: meta.hostName,
                    platform: meta.platform,
                    fingerprint: meta.fingerprint,
                    deviceIdHash: meta.deviceIdHash,
                    version: meta.version,
                    host: existing.host,
                    port: existing.port
                )
                rebuildDeviceList()
                continue
            }

            if pendingConnections[key] == nil {
                resolve(endpoint: result.endpoint, key: key, meta: meta, generation: currentGen)
            }
        }

        // 清理已离线的服务与悬挂解析连接。
        let staleKeys = Set(serviceRecords.keys).union(resolvedByService.keys).union(pendingConnections.keys)
            .subtracting(liveKeys)
        for stale in staleKeys {
            timeoutTasks.removeValue(forKey: stale)?.cancel()
            if let old = pendingConnections.removeValue(forKey: stale) {
                old.stateUpdateHandler = nil
                old.cancel()
            }
            resolveTokens.removeValue(forKey: stale)
            serviceRecords.removeValue(forKey: stale)
            resolvedByService.removeValue(forKey: stale)
        }
        rebuildDeviceList()
    }

    private func resolve(endpoint: NWEndpoint, key: String, meta: ServiceMeta, generation currentGen: UInt64) {
        let parameters = NWParameters.tcp
        parameters.includePeerToPeer = true
        parameters.prohibitedInterfaceTypes = [.cellular]

        let token = UUID()
        let connection = NWConnection(to: endpoint, using: parameters)
        resolveTokens[key] = token
        pendingConnections[key] = connection

        // 3s 超时兜底，防止防火墙拦截或响应缓慢导致连接挂起。
        timeoutTasks[key]?.cancel()
        timeoutTasks[key] = Task { @MainActor [weak self] in
            do {
                try await Task.sleep(nanoseconds: Self.resolveTimeoutNanoseconds)
            } catch {
                return
            }
            guard let self, self.generation == currentGen, self.resolveTokens[key] == token else { return }
            self.finishPending(key: key)
        }

        connection.stateUpdateHandler = { [weak self, weak connection] state in
            let remoteEndpoint = connection?.currentPath?.remoteEndpoint
            Task { @MainActor [weak self] in
                guard let self, self.generation == currentGen, self.resolveTokens[key] == token else {
                    return
                }

                switch state {
                case .preparing, .ready:
                    if let remote = remoteEndpoint,
                       let resolved = Self.extractHostPort(from: remote) {
                        // 优先采用 IPv4；若仅拿到 IPv6 则等到 .ready 再落定。
                        if resolved.isIPv4 || state == .ready {
                            self.recordResolved(key: key, meta: meta, host: resolved.host, port: resolved.port)
                            self.finishPending(key: key)
                        }
                    } else if state == .ready {
                        self.finishPending(key: key)
                    }
                case .failed, .cancelled:
                    self.finishPending(key: key)
                default:
                    break
                }
            }
        }

        connection.start(queue: queue)
    }

    private func finishPending(key: String) {
        timeoutTasks.removeValue(forKey: key)?.cancel()
        resolveTokens.removeValue(forKey: key)
        if let old = pendingConnections.removeValue(forKey: key) {
            old.stateUpdateHandler = nil
            old.cancel()
        }
    }

    private func recordResolved(key: String, meta: ServiceMeta, host: String, port: UInt16) {
        let latestMeta = serviceRecords[key] ?? meta
        let stableId = latestMeta.fingerprint.isEmpty
            ? (host.contains(":") ? "[\(host)]:\(port)" : "\(host):\(port)")
            : latestMeta.fingerprint.lowercased()
        let device = LanDiscoveredDevice(
            id: stableId,
            hostName: latestMeta.hostName,
            platform: latestMeta.platform,
            fingerprint: latestMeta.fingerprint,
            deviceIdHash: latestMeta.deviceIdHash,
            version: latestMeta.version,
            host: host,
            port: port
        )
        resolvedByService[key] = device
        rebuildDeviceList()
    }

    private func rebuildDeviceList() {
        var deduped: [String: LanDiscoveredDevice] = [:]
        for item in resolvedByService.values {
            let dedupeKey = item.fingerprint.isEmpty ? item.endpoint : item.fingerprint.lowercased()
            if let existing = deduped[dedupeKey] {
                if !existing.isIPv4 && item.isIPv4 {
                    deduped[dedupeKey] = item
                }
            } else {
                deduped[dedupeKey] = item
            }
        }
        devices = deduped.values.sorted { lhs, rhs in
            let order = lhs.hostName.localizedCaseInsensitiveCompare(rhs.hostName)
            if order != .orderedSame { return order == .orderedAscending }
            return lhs.endpoint < rhs.endpoint
        }
    }

    private func serviceKey(for endpoint: NWEndpoint) -> String {
        if case .service(let name, let type, let domain, let interface) = endpoint {
            return "\(name)|\(type)|\(domain)|\(interface?.name ?? "")"
        }
        return endpoint.debugDescription
    }

    private func parseMetadata(_ metadata: NWBrowser.Result.Metadata, fallbackName: String) -> ServiceMeta {
        var host = ""
        var plat = ""
        var fp = ""
        var didh = ""
        var version = ""

        if case .bonjour(let txt) = metadata {
            host = Self.txtString(txt, key: "host")
            plat = Self.txtString(txt, key: "plat")
            fp = Self.txtString(txt, key: "fp")
            didh = Self.txtString(txt, key: "didh")
            version = Self.txtString(txt, key: "v")
        }

        let displayName = host.isEmpty ? fallbackName : host
        return ServiceMeta(
            fallbackName: fallbackName,
            hostName: displayName.isEmpty ? NSLocalizedString("局域网主机", comment: "") : displayName,
            platform: Self.parsePlatform(plat),
            fingerprint: fp,
            deviceIdHash: didh,
            version: version
        )
    }

    private static func txtString(_ record: NWTXTRecord, key: String) -> String {
        guard let entry = record.getEntry(for: key) else { return "" }
        switch entry {
        case .string(let value):
            return value.trimmingCharacters(in: .whitespacesAndNewlines)
        case .data(let data):
            return String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
        default:
            return ""
        }
    }

    private static func parsePlatform(_ raw: String) -> RemoteHostPlatform {
        switch raw.lowercased() {
        case "win", "windows": return .windows
        case "mac", "macos", "osx", "darwin": return .macos
        case "linux": return .linux
        case "ios", "ipad", "iphone", "ipados": return .ios
        case "android": return .android
        case "harmony", "harmonyos": return .harmonyos
        default: return .unknown
        }
    }

    private static func extractHostPort(from endpoint: NWEndpoint) -> (host: String, port: UInt16, isIPv4: Bool)? {
        guard case .hostPort(let host, let port) = endpoint else { return nil }
        let portValue = port.rawValue
        guard portValue > 0 else { return nil }
        switch host {
        case .ipv4(let address):
            let raw = String(describing: address)
            let stripped = raw.split(separator: "%", maxSplits: 1).first.map(String.init) ?? raw
            guard !stripped.isEmpty, stripped != "0.0.0.0" else { return nil }
            return (stripped, portValue, true)
        case .ipv6(let address):
            let raw = String(describing: address)
            let stripped = raw.split(separator: "%", maxSplits: 1).first.map(String.init) ?? raw
            guard !stripped.isEmpty, stripped != "::", !stripped.lowercased().hasPrefix("fe80:") else {
                return nil
            }
            return (stripped, portValue, false)
        case .name(let name, _):
            let clean = name.trimmingCharacters(in: CharacterSet(charactersIn: " ."))
            guard !clean.isEmpty else { return nil }
            return (clean, portValue, false)
        @unknown default:
            return nil
        }
    }
}
