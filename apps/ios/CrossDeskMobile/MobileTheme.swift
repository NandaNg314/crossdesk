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
