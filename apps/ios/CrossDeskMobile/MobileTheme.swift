import SwiftUI
import UIKit

enum ThemeMode: String, CaseIterable {
    static let preference = "themeMode"
    case system, light, dark

    var scheme: ColorScheme? {
        switch self {
        case .system: return nil
        case .light: return .light
        case .dark: return .dark
        }
    }

    var title: String {
        switch self {
        case .system: return NSLocalizedString("跟随系统主题", comment: "")
        case .light: return NSLocalizedString("亮色", comment: "")
        case .dark: return NSLocalizedString("暗色", comment: "")
        }
    }
}

// Dynamic UIColors also update existing UIKit controls inside SwiftUI sheets.
enum MobileTheme {
    static func color(_ rgb: UInt32, alpha: CGFloat = 1) -> UIColor {
        UIColor(red: CGFloat((rgb >> 16) & 255) / 255,
                green: CGFloat((rgb >> 8) & 255) / 255,
                blue: CGFloat(rgb & 255) / 255,
                alpha: alpha)
    }

    static func dynamic(_ lightRgb: UInt32, _ darkRgb: UInt32,
                        lightAlpha: CGFloat = 1, darkAlpha: CGFloat = 1) -> UIColor {
        let light = color(lightRgb, alpha: lightAlpha)
        let dark = color(darkRgb, alpha: darkAlpha)
        return UIColor { traits in
            traits.userInterfaceStyle == .dark ? dark : light
        }
    }

    static func adaptive(_ light: UIColor, _ rgb: UInt32, lightOpacity: CGFloat = 1) -> UIColor {
        let dark = color(rgb, alpha: 1)
        return UIColor { traits in
            if traits.userInterfaceStyle == .dark { return dark }
            let resolved = light.resolvedColor(with: traits)
            if lightOpacity == 1 { return resolved }
            return resolved.withAlphaComponent(resolved.cgColor.alpha * lightOpacity)
        }
    }

    // 统一 Apple HIG / Linear 色板（浅色 #F5F5F7 / 白色卡片，深色 #09090B / #121215 卡片）
    static let canvas = Color(uiColor: dynamic(0xF5F5F7, 0x09090B))
    static let surface = Color(uiColor: dynamic(0xFFFFFF, 0x121215))
    static let document = dynamic(0xFFFFFF, 0x121215)
    static let input = Color(uiColor: dynamic(0xF2F2F5, 0x1A1A20))
    static let focusedInput = Color(uiColor: dynamic(0xFFFFFF, 0x1E1E24))
    static let ink = Color(uiColor: dynamic(0x1D1D1F, 0xEDEDEF))
    static let secondary = Color(uiColor: dynamic(0x6E6E73, 0x9898A0))
    static let accent = Color(uiColor: dynamic(0x0071E3, 0x0A84FF))
    static let primaryFill = dynamic(0x0071E3, 0x0A84FF)
    static let success = Color(uiColor: dynamic(0x1B7A37, 0x30D158))
    static let warning = Color(uiColor: dynamic(0x8A5300, 0xFF9F0A))
    static let error = Color(uiColor: dynamic(0xC8232C, 0xFF453A))
    static let separator = Color(uiColor: dynamic(0x000000, 0xFFFFFF, lightAlpha: 0.06, darkAlpha: 0.07))
    static let hairline = Color(uiColor: dynamic(0x000000, 0xFFFFFF, lightAlpha: 0.06, darkAlpha: 0.07))
    static let placeholder = Color(uiColor: dynamic(0x8E8E93, 0x71717A))
    static let placeholderSurface = Color(uiColor: dynamic(0xF2F2F5, 0x1A1A20))
    static let switchOn = Color(uiColor: dynamic(0x0071E3, 0x0A84FF))
    static let switchOff = Color(uiColor: dynamic(0xD1D1D6, 0x3A3A42))
    static let badge = Color(uiColor: dynamic(0xECECF0, 0x1C1C22))
    static let passwordInput = Color(uiColor: dynamic(0xF2F2F5, 0x1A1A20))
    static let statusGreen = Color(uiColor: color(0x30D158))
    static let statusOrange = Color(uiColor: color(0xFF9F0A))
    static let statusRed = Color(uiColor: color(0xFF453A))
    static let glassSurface = Color(uiColor: color(0x121215, alpha: 0.92))
    static let glassControl = Color(uiColor: color(0x1E1E24, alpha: 0.92))
    static let glassHairline = Color(uiColor: color(0xFFFFFF, alpha: 0.09))

    static func edge(_ lightOpacity: CGFloat) -> Color {
        Color(uiColor: dynamic(0x000000, 0xFFFFFF,
                               lightAlpha: min(0.14, max(0.06, 0.14 * lightOpacity)),
                               darkAlpha: 0.08))
    }

    @MainActor static func configureSegments() {
        let control = UISegmentedControl.appearance()
        control.backgroundColor = dynamic(0x000000, 0xFFFFFF, lightAlpha: 0.05, darkAlpha: 0.06)
        control.selectedSegmentTintColor = dynamic(0xFFFFFF, 0x282830)
        control.setTitleTextAttributes([
            .foregroundColor: dynamic(0x1D1D1F, 0xEDEDEF),
            .font: UIFont.systemFont(ofSize: 13, weight: .medium)
        ], for: .selected)
        control.setTitleTextAttributes([
            .foregroundColor: dynamic(0x6E6E73, 0x9898A0),
            .font: UIFont.systemFont(ofSize: 13, weight: .regular)
        ], for: .normal)
    }
}

// MARK: - 统一深色玻璃 Token（单一来源）

/// 深色玻璃浮层固定色板：不依赖系统浅/深色 trait，避免浅色模式下动态 UIColor
/// 解析为黑字导致浮球菜单 / 悬浮编辑器不可读。
enum FloatingGlass {
    static let surface = Color(red: 0x16 / 255, green: 0x16 / 255, blue: 0x1A / 255).opacity(0.92)
    static let hairline = Color.white.opacity(0.14)
    static let textPrimary = Color(red: 0xED / 255, green: 0xED / 255, blue: 0xEF / 255)
    static let textSecondary = Color.white.opacity(0.72)
    static let textMuted = Color.white.opacity(0.45)
    static let accent = Color(red: 0x0A / 255, green: 0x84 / 255, blue: 1.0)
    static let success = Color(red: 0x30 / 255, green: 0xD1 / 255, blue: 0x58 / 255)
    static let warning = Color(red: 0xFF / 255, green: 0x9F / 255, blue: 0x0A / 255)
    static let error = Color(red: 0xFF / 255, green: 0x45 / 255, blue: 0x3A / 255)
    static let destructiveFill = Color(red: 0xC8 / 255, green: 0x23 / 255, blue: 0x2C / 255)
    static let destructiveSoft = Color(red: 0xFF / 255, green: 0x45 / 255, blue: 0x3A / 255).opacity(0.14)
    static let teal = Color(red: 0x65 / 255, green: 0xDD / 255, blue: 0xCD / 255)
    static let controlFill = Color.white.opacity(0.10)
    static let controlBorder = Color.white.opacity(0.14)
    static let selectedBorder = Color.white.opacity(0.24)
    static let inputFill = Color.white.opacity(0.08)
    static let badgeFill = Color.white.opacity(0.12)
    static let cardFill = Color.white.opacity(0.055)
    static let cardBorder = Color.white.opacity(0.10)
    static let scrim = Color.black.opacity(0.36)
    static let hudSurface = Color(red: 0x12 / 255, green: 0x12 / 255, blue: 0x15 / 255).opacity(0.90)
}

/// 远程键盘固定深色调色板（键盘面板、快捷键面板共用）。
enum RemoteKeyboardPalette {
    static let background = Color(red: 0x12 / 255.0, green: 0x12 / 255.0, blue: 0x15 / 255.0)
    static let characterKey = Color(red: 0x24 / 255.0, green: 0x24 / 255.0, blue: 0x2B / 255.0)
    static let specialKey = Color(red: 0x1A / 255.0, green: 0x1A / 255.0, blue: 0x20 / 255.0)
    static let pressedKey = Color(red: 0x2E / 255.0, green: 0x2E / 255.0, blue: 0x38 / 255.0)
    static let activeKey = Color(red: 0x0A / 255.0, green: 0x84 / 255.0, blue: 0xFF / 255.0, opacity: 0.28)
    static let activeText = Color(red: 0x64 / 255.0, green: 0xB5 / 255.0, blue: 0xFF / 255.0)
    static let keyText = Color(red: 0xED / 255.0, green: 0xED / 255.0, blue: 0xEF / 255.0)
    static let keyShadow = Color.black.opacity(0.30)
}

/// 顶部 HUD 深色玻璃胶囊（toast / 仅观看提示 / 编辑器提示共用）。
struct HudCapsule: View {
    let text: String

    var body: some View {
        Text(text)
            .font(.system(size: 13, weight: .medium))
            .multilineTextAlignment(.center)
            .foregroundStyle(FloatingGlass.textPrimary)
            .padding(.horizontal, 16)
            .padding(.vertical, 9)
            .background(Capsule().fill(FloatingGlass.hudSurface))
            .overlay(Capsule().strokeBorder(FloatingGlass.hairline, lineWidth: 0.8))
            .shadow(color: .black.opacity(0.32), radius: 10, y: 4)
    }
}

// The session HUD is behind presented editor sheets.
struct KeymapNotice: View {
    let message: String?

    var body: some View {
        if let message {
            Text(message)
                .font(.callout)
                .multilineTextAlignment(.center)
                .foregroundStyle(FloatingGlass.textPrimary)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
                .background(FloatingGlass.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .strokeBorder(FloatingGlass.hairline, lineWidth: 0.8)
                }
                .shadow(color: .black.opacity(0.28), radius: 8, y: 3)
                .padding(.horizontal)
        }
    }
}

struct PressScaleButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.98 : 1)
            .animation(.timingCurve(0.22, 1, 0.36, 1, duration: 0.15), value: configuration.isPressed)
    }
}

extension View {
    func mobileListBackground() -> some View {
        scrollContentBackground(.hidden)
            .background(MobileTheme.canvas.ignoresSafeArea())
    }
}
