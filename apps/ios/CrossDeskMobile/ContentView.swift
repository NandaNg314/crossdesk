import SwiftUI
import UIKit

enum MobileLayout {
    static let twoColumnBreakpoint: CGFloat = 900
    static let homeMaximumWidth: CGFloat = 1200
    static let readableMaximumWidth: CGFloat = 720
}

extension View {
    // Keep change callbacks available on iOS 16 without using the deprecated
    // overload on newer systems. Neither branch fires on initial appearance.
    @ViewBuilder
    func onValueChange<Value: Equatable>(of value: Value,
                                         perform action: @escaping (Value) -> Void) -> some View {
        if #available(iOS 17.0, *) {
            onChange(of: value) { _, newValue in action(newValue) }
        } else {
            onChange(of: value, perform: action)
        }
    }

    func readableContentWidth() -> some View {
        frame(maxWidth: MobileLayout.readableMaximumWidth)
            .frame(maxWidth: .infinity)
    }
}

enum HomeDestination: Hashable {
    case settings
    case announcements
    case announcement(AnnouncementSelection)
}

struct ContentView: View {
    @AppStorage(ThemeMode.preference) private var themeMode = ThemeMode.system
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject var session: RemoteSessionModel

    var body: some View {
        Group {
            if session.sessionVisible {
                RemoteSessionView(session: session)
                    .transition(.opacity)
            } else {
                NavigationStack {
                    ConnectionHomeView(session: session)
                        .navigationTitle("")
                        .navigationBarTitleDisplayMode(.inline)
                        // Keep inbox and detail in the same value-based stack.
                        // Mixing an isPresented inbox with a value-based detail
                        // can reinsert the inbox above the detail on updates.
                        .navigationDestination(for: HomeDestination.self) { destination in
                            switch destination {
                            case .settings:
                                ServerSettingsView(session: session)
                            case .announcements:
                                AnnouncementInboxView(session: session, inbox: session.announcements)
                            case .announcement(let selection):
                                AnnouncementDetailView(inbox: session.announcements, selection: selection)
                            }
                        }
                }
                .toolbarBackground(MobileTheme.canvas, for: .navigationBar)
                .toolbarBackground(.visible, for: .navigationBar)
                .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.2), value: session.sessionVisible)
        .environmentObject(session.appUpdates)
        .tint(MobileTheme.accent)
        .sheet(isPresented: Binding(
            get: { session.privacyNoticeVisible },
            set: { if !$0 { session.dismissPrivacyNotice() } }
        )) {
            PrivacyConsentView(session: session)
                .presentationDetents([.large])
                .presentationDragIndicator(.hidden)
                .interactiveDismissDisabled()
        }
        .alert(NSLocalizedString("连接提示", comment: ""), isPresented: Binding(
            get: { session.connectionFailureMessage != nil },
            set: { if !$0 { session.dismissConnectionFailure() } }
        )) {
            Button(NSLocalizedString("复制最近故障信息", comment: "")) { session.copyDiagnostics(lastFailure: true) }
            if let change = session.hostKeyChange {
                Button(NSLocalizedString("连接新设备", comment: "")) {
                    session.requestedPasswordPrompt = .init(target: change.target, expectedKey: change.observed)
                }
                Button(NSLocalizedString("复制指纹", comment: "")) { UIPasteboard.general.string = change.expected + "\n" + change.observed }
            }
            if let retry = session.rejectedPasswordPrompt {
                Button(NSLocalizedString("重试", comment: "")) { session.requestedPasswordPrompt = retry }
            }
            Button(NSLocalizedString("确定", comment: ""), role: .cancel) { session.dismissConnectionFailure() }
        } message: {
            Text(session.connectionFailureMessage ?? "")
        }
        .preferredColorScheme(themeMode.scheme)
        .onAppear {
            if !session.sessionVisible {
                AppOrientation.endSession()
            }
            if scenePhase == .active {
                session.applicationDidBecomeActive()
            }
        }
        .onValueChange(of: scenePhase) { phase in
            if phase == .active {
                session.applicationDidBecomeActive()
            } else {
                AppOrientation.suspend()
                if phase == .background {
                    session.applicationDidEnterBackground()
                }
            }
        }
    }
}

private struct KeyboardDismissTapView: UIViewRepresentable {
    let onDismiss: () -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onDismiss: onDismiss)
    }

    func makeUIView(context: Context) -> UIView {
        let view = UIView(frame: .zero)
        view.backgroundColor = .clear
        view.isUserInteractionEnabled = false
        installRecognizer(for: view, coordinator: context.coordinator)
        return view
    }

    func updateUIView(_ view: UIView, context: Context) {
        context.coordinator.onDismiss = onDismiss
        installRecognizer(for: view, coordinator: context.coordinator)
    }

    static func dismantleUIView(_ view: UIView, coordinator: Coordinator) {
        coordinator.uninstall()
    }

    private func installRecognizer(for view: UIView, coordinator: Coordinator) {
        DispatchQueue.main.async { [weak view, weak coordinator] in
            guard let window = view?.window else { return }
            coordinator?.install(in: window)
        }
    }

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var onDismiss: () -> Void
        private weak var window: UIWindow?
        private var recognizer: UITapGestureRecognizer?

        init(onDismiss: @escaping () -> Void) {
            self.onDismiss = onDismiss
        }

        func install(in window: UIWindow) {
            guard self.window !== window || recognizer == nil else { return }
            uninstall()

            let recognizer = UITapGestureRecognizer(target: self,
                                                    action: #selector(didTapOutsideInput))
            recognizer.cancelsTouchesInView = false
            recognizer.delegate = self
            window.addGestureRecognizer(recognizer)
            self.window = window
            self.recognizer = recognizer
        }

        func uninstall() {
            if let recognizer {
                window?.removeGestureRecognizer(recognizer)
            }
            recognizer = nil
            window = nil
        }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                               shouldReceive touch: UITouch) -> Bool {
            var touchedView = touch.view
            while let view = touchedView {
                if view is UITextField || view is UITextView {
                    return false
                }
                touchedView = view.superview
            }
            return true
        }

        @objc private func didTapOutsideInput() {
            onDismiss()
            window?.endEditing(true)
        }
    }
}

private struct HomeScrollBounds: UIViewRepresentable {
    var bounces: Bool

    final class Marker: UIView {
        var bounces = false

        override func didMoveToWindow() {
            super.didMoveToWindow()
            apply()
        }

        func apply() {
            guard window != nil else { return }
            // Only the enclosing home scroll view should stop at its bounds.
            var ancestor = superview
            while let view = ancestor {
                if let scrollView = view as? UIScrollView {
                    scrollView.bounces = bounces
                    return
                }
                ancestor = view.superview
            }
        }
    }

    func makeUIView(context: Context) -> Marker {
        let marker = Marker()
        marker.bounces = bounces
        return marker
    }

    func updateUIView(_ view: Marker, context: Context) {
        view.bounces = bounces
        view.apply()
    }
}

private struct ConnectionHomeView: View {
    @Environment(\.scenePhase) private var scenePhase
    @EnvironmentObject private var appUpdates: AppUpdateChecker
    @ObservedObject var session: RemoteSessionModel
    @StateObject private var lanDiscovery = LanDeviceDiscovery()
    @FocusState private var remoteIDFocused: Bool
    @State private var passwordPromptVisible = false
    @State private var promptRemoteID = ""
    @State private var promptViewOnly = false
    @State private var replacementKey: String?
    @State private var promptPassword = ""
    @State private var promptRememberPassword = false
    @State private var groupFilter: String?
    @State private var groupDevice: RecentConnection?
    @State private var wakeDevice: RecentConnection?
    @State private var connectAfterWake: String?
    @State private var passwordEdit: RecentPasswordEdit?
    @State private var groupToDelete: (name: String, history: ConnectionHistory)?

    @Environment(\.colorScheme) private var colorScheme
    private var connectionAccent: Color { MobileTheme.accent }

    private var trimmedRemoteID: String {
        session.remoteID.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var groupedRemoteID: Binding<String> {
        Binding(
            get: { formatRemoteID(session.remoteID) },
            set: { value in
                session.remoteID = value.allSatisfy { $0.isNumber || $0 == " " } ? value.replacingOccurrences(of: " ", with: "") : value
            }
        )
    }

    private var signalIsConnected: Bool { session.signalConnected }
    private var signalHasError: Bool { session.signalHasError }

    private var signalTint: Color {
        if signalIsConnected { return MobileTheme.success }
        if signalHasError { return MobileTheme.error }
        return MobileTheme.warning
    }

    private var signalDotColor: Color {
        if signalIsConnected { return MobileTheme.statusGreen }
        if signalHasError { return MobileTheme.statusRed }
        return MobileTheme.statusOrange
    }

    private func recentConnectionColumns(windowWidth: CGFloat) -> [GridItem] {
        if windowWidth >= 600 {
            return [GridItem(.adaptive(minimum: 180), spacing: 12, alignment: .top)]
        }
        return [
            GridItem(.flexible(), spacing: 12, alignment: .top),
            GridItem(.flexible(), spacing: 12, alignment: .top)
        ]
    }

    private var recentGroups: [String] {
        Set(session.recentConnections.flatMap(\.groups)).sorted()
    }

    private var orderedRecentConnections: [RecentConnection] {
        session.recentConnections.enumerated()
            .filter { entry in
                guard let groupFilter else { return true }
                return groupFilter.isEmpty ? entry.element.groups.isEmpty : entry.element.groups.contains(groupFilter)
            }
            .sorted { lhs, rhs in
                let lhsOnline = session.isRecentConnectionOnline(lhs.element)
                let rhsOnline = session.isRecentConnectionOnline(rhs.element)
                if lhsOnline != rhsOnline { return lhsOnline }
                return lhs.offset < rhs.offset
            }
            .map(\.element)
    }

    var body: some View {
        ZStack {
            MobileTheme.canvas.ignoresSafeArea()

            GeometryReader { proxy in
                let isWide = proxy.size.width >= MobileLayout.twoColumnBreakpoint
                // AnyLayout keeps the fields, focus and scroll view alive when
                // rotation or iPad multitasking crosses the layout breakpoint.
                let layout = isWide
                    ? AnyLayout(HStackLayout(alignment: .top, spacing: 24))
                    : AnyLayout(VStackLayout(spacing: 20))

                ScrollView(.vertical) {
                    layout {
                        VStack(spacing: 16) {
                            remoteConnectionPanel
                            lanDevicesPanel
                        }
                        .frame(width: isWide ? 360 : nil)
                        recentConnectionsPanel(windowWidth: proxy.size.width, isWide: isWide)
                            .id(session.history.key)
                            .alert(NSLocalizedString("删除分组", comment: ""),
                                   isPresented: Binding(get: { groupToDelete != nil },
                                                        set: { if !$0 { groupToDelete = nil } }),
                                   presenting: groupToDelete) { group in
                                Button(NSLocalizedString("删除", comment: ""), role: .destructive) {
                                    session.deleteGroup(group.name, in: group.history)
                                }
                                Button(NSLocalizedString("取消", comment: ""), role: .cancel) {}
                            } message: { group in
                                Text(verbatim: group.name + "\n" + NSLocalizedString("组内设备和连接记录将保留。", comment: ""))
                            }
                            .frame(maxHeight: isWide ? .infinity : nil)
                    }
                    .frame(maxWidth: MobileLayout.homeMaximumWidth)
                    // 仅宽屏双栏固定高度并启用内部滚动；窄屏单栏走外层一体流式滚动。
                    .frame(height: isWide ? max(260, proxy.size.height - 36) : nil,
                           alignment: .top)
                    .frame(maxWidth: .infinity)
                    .padding(.horizontal, 20)
                    .padding(.top, 24)
                    .padding(.bottom, 12)
                    .background {
                        HomeScrollBounds(bounces: !isWide).allowsHitTesting(false)
                    }
                }
                .scrollDismissesKeyboard(.interactively)
            }

            if session.isConnecting {
                connectionProgressOverlay
            }

        }
        .toolbar {
            if #available(iOS 26.0, *) {
                navigationToolbar.sharedBackgroundVisibility(.hidden)
            } else {
                navigationToolbar
            }
        }
        .background {
            KeyboardDismissTapView {
                remoteIDFocused = false
            }
            .allowsHitTesting(false)
        }
        .sheet(isPresented: $passwordPromptVisible) {
            PasswordPromptView(remoteID: promptRemoteID,
                               password: $promptPassword,
                               rememberPassword: $promptRememberPassword) {
                guard passwordPromptVisible, session.canStartConnection else { return }
                passwordPromptVisible = false
                session.remoteID = promptRemoteID
                let submittedPassword = promptRemoteID.contains(":")
                    ? PasswordPromptView.normalizedDirectPassword(promptPassword)
                    : promptPassword
                session.connect(password: submittedPassword,
                                rememberPassword: promptRememberPassword, viewOnly: promptViewOnly,
                                replacement: replacementKey)
            }
            .presentationDetents([.height(360), .large])
            .presentationDragIndicator(.visible)
        }
        .onValueChange(of: session.requestedPasswordPrompt) { prompt in
            guard let prompt else { return }
            session.requestedPasswordPrompt = nil
            connectOrPromptForPassword(for: prompt.target, viewOnly: session.viewOnly, replacement: prompt.expectedKey)
        }
        .sheet(item: $wakeDevice, onDismiss: {
            guard let id = connectAfterWake else { return }
            connectAfterWake = nil
            guard session.hasNetworkConsent, UIApplication.shared.applicationState == .active else { return }
            connectOrPromptForPassword(for: id, viewOnly: session.connectViewOnly)
        }) { device in
            WakeEditor(session: session, device: device, scope: session.history) {
                connectAfterWake = device.id
            }
        }
        .sheet(item: $groupDevice) { device in
            RecentGroupEditor(device: device, groups: recentGroups) { groups in
                session.editRecentConnection(device.id, groups: groups)
            }
            .presentationDetents([.medium, .large])
        }
        .sheet(item: $passwordEdit) { edit in
            RecentPasswordEditor(device: edit.device, lock: edit.lock) { password, blank in
                session.editRecentPassword(edit.id, in: edit.history, lock: edit.lock, password: password, blank: blank)
            }
            .presentationDetents([.medium, .large])
        }
        .onValueChange(of: session.history) { _ in
            passwordPromptVisible = false
            promptRemoteID = ""
            promptPassword = ""
            promptRememberPassword = false
            groupFilter = nil
            groupDevice = nil
            wakeDevice = nil
            connectAfterWake = nil
            passwordEdit = nil
            groupToDelete = nil
        }
        .onValueChange(of: recentGroups) { groups in
            if let groupFilter, !groupFilter.isEmpty, !groups.contains(groupFilter) {
                self.groupFilter = nil
            }
        }
        .alert(NSLocalizedString("设备离线", comment: ""), isPresented: Binding(
            get: { session.deviceOfflineAlertVisible },
            set: { visible in
                if !visible { session.dismissDeviceOfflineAlert() }
            }
        )) {
            Button(NSLocalizedString("确定", comment: "")) {
                session.dismissDeviceOfflineAlert()
            }
        }
        .onAppear {
            updateLanDiscoveryState()
        }
        .onValueChange(of: scenePhase) { _ in
            updateLanDiscoveryState()
        }
        .onValueChange(of: session.hasNetworkConsent) { _ in
            updateLanDiscoveryState()
        }
        .onValueChange(of: session.sessionVisible) { _ in
            updateLanDiscoveryState()
        }
        .onDisappear {
            remoteIDFocused = false
            lanDiscovery.stop()
        }
    }

    private func updateLanDiscoveryState() {
        if session.hasNetworkConsent && scenePhase == .active && !session.sessionVisible {
            lanDiscovery.start()
        } else {
            lanDiscovery.stop()
        }
    }

    @ToolbarContentBuilder
    private var navigationToolbar: some ToolbarContent {
        ToolbarItem(placement: .navigationBarLeading) {
            if session.hasNetworkConsent {
                signalStatusBadge
                    .fixedSize(horizontal: true, vertical: false)
            } else {
                Button {
                    remoteIDFocused = false
                    session.showPrivacyNotice()
                } label: {
                    signalStatusBadge
                        .fixedSize(horizontal: true, vertical: false)
                }
                .buttonStyle(.plain)
                .accessibilityHint(NSLocalizedString("打开隐私政策", comment: ""))
            }
        }
        ToolbarItem(placement: announcementPlacement) {
            NavigationLink(value: HomeDestination.announcements) {
                AnnouncementBadge(inbox: session.announcements)
            }
            .foregroundStyle(MobileTheme.ink)
            .disabled(session.isConnecting)
        }
        ToolbarItem(placement: .navigationBarTrailing) {
            NavigationLink(value: HomeDestination.settings) {
                Image(systemName: "gearshape")
                    .font(.system(size: 18, weight: .semibold))
                    .frame(width: 40, height: 40)
                    .background(MobileTheme.surface,
                                in: RoundedRectangle(cornerRadius: 10,
                                                     style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .strokeBorder(MobileTheme.hairline, lineWidth: 1)
                    }
                    .overlay(alignment: .topTrailing) {
                        if appUpdates.updateAvailable {
                            Text("!")
                                .font(.system(size: 10, weight: .bold))
                                .foregroundStyle(.white)
                                .frame(width: 16, height: 16)
                                .background(.red, in: Circle())
                                .offset(x: 5, y: -3)
                                .accessibilityHidden(true)
                        }
                    }
            }
            .foregroundStyle(MobileTheme.ink)
            .disabled(session.isConnecting)
            .accessibilityLabel(appUpdates.updateAvailable ? NSLocalizedString("设置，有新版本", comment: "") : NSLocalizedString("设置", comment: ""))
        }
    }

    private var announcementPlacement: ToolbarItemPlacement {
        #if canImport(SwiftUI, _version: 8.0.85)
        if #available(iOS 27.0, *) { return .topBarPinnedTrailing }
        #endif
        return .navigationBarTrailing
    }

    private var signalStatusBadge: some View {
        HStack(spacing: 6) {
            if session.hasNetworkConsent {
                Circle()
                    .fill(signalDotColor)
                    .frame(width: 6, height: 6)
                    .accessibilityHidden(true)
            }
            Text(session.signalStatus)
                .font(.caption.weight(.semibold))
                .lineLimit(1)
        }
        .foregroundStyle(signalTint)
        .padding(.horizontal, 11)
        // Leave room for both toolbar actions even when the status is an error.
        .frame(maxWidth: 160, minHeight: 34, maxHeight: 34, alignment: .leading)
        .background(signalTint.opacity(0.11), in: Capsule())
        .overlay {
            Capsule()
                .stroke(signalTint.opacity(0.22), lineWidth: 1)
        }
        .contentShape(Capsule())
    }

    private var remoteConnectionPanel: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Text(NSLocalizedString("远程桌面", comment: ""))
                    .font(.title3.weight(.bold))
                Spacer(minLength: 12)
                Toggle(NSLocalizedString("仅观看", comment: ""), isOn: $session.connectViewOnly)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(MobileTheme.secondary)
                    .toggleStyle(ConnectionModeToggleStyle())
                    .disabled(session.isConnecting)
            }

            HStack(spacing: 10) {
                let placeholder = NSLocalizedString("设备 ID、IP 或域名", comment: "")
                TextField(placeholder, text: groupedRemoteID,
                          prompt: Text(placeholder).foregroundColor(MobileTheme.placeholder))
                    .keyboardType(.asciiCapable)
                    .textContentType(.username)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .font(.system(.title3, design: .rounded).weight(.semibold))
                    .monospacedDigit()
                    .focused($remoteIDFocused)
                    .padding(.horizontal, 15)
                    .frame(height: 54)
                    .background(remoteIDFocused ? MobileTheme.focusedInput : MobileTheme.input,
                                in: RoundedRectangle(cornerRadius: 12,
                                                     style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .stroke(remoteIDFocused
                                    ? connectionAccent
                                    : MobileTheme.edge(0.4),
                                    lineWidth: remoteIDFocused ? 2 : 1)
                    }
                    .shadow(color: remoteIDFocused
                            ? connectionAccent.opacity(0.12) : .clear,
                            radius: 8, y: 2)

                Button {
                    connectOrPromptForPassword(for: trimmedRemoteID, viewOnly: session.connectViewOnly)
                } label: {
                    Text(NSLocalizedString("连接", comment: ""))
                        .font(.system(size: 16, weight: .semibold))
                        .lineLimit(1)
                        .minimumScaleFactor(0.65)
                        .frame(width: 96, height: 54)
                        .foregroundStyle(.white)
                        .background(Color(uiColor: MobileTheme.primaryFill))
                        .clipShape(RoundedRectangle(cornerRadius: 12,
                                                    style: .continuous))
                }
                .buttonStyle(PressScaleButtonStyle())
                .disabled(trimmedRemoteID.isEmpty || session.isConnecting)
                .opacity(trimmedRemoteID.isEmpty || session.isConnecting ? (colorScheme == .dark ? 0.6 : 0.45) : 1)
                .accessibilityLabel(NSLocalizedString("连接", comment: ""))
            }
        }
        .padding(18)
        .background(MobileTheme.surface,
                    in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(MobileTheme.hairline, lineWidth: 1)
        }
        .shadow(color: colorScheme == .dark ? .clear : .black.opacity(0.04), radius: 12, y: 4)
    }

    private func lanPlatformSymbol(_ platform: RemoteHostPlatform) -> String {
        switch platform {
        case .windows: return "display"
        case .macos: return "laptopcomputer"
        case .linux: return "terminal"
        case .ios: return "iphone"
        case .unknown, .android, .harmonyos: return "desktopcomputer"
        }
    }

    private var lanDevicesPanel: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 6) {
                Image(systemName: "wifi")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(!signalIsConnected && !lanDiscovery.devices.isEmpty
                                     ? MobileTheme.success : MobileTheme.secondary)
                    .accessibilityHidden(true)
                Text(NSLocalizedString("局域网设备", comment: ""))
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(MobileTheme.ink)
                if !signalIsConnected && !lanDiscovery.devices.isEmpty {
                    Text(NSLocalizedString("局域网直连可用", comment: ""))
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(MobileTheme.success)
                        .lineLimit(1)
                }
                Spacer(minLength: 4)
                if lanDiscovery.isScanning && lanDiscovery.devices.isEmpty {
                    ProgressView()
                        .controlSize(.mini)
                }
                Button {
                    if session.hasNetworkConsent {
                        lanDiscovery.refresh()
                    } else {
                        session.showPrivacyNotice()
                    }
                } label: {
                    Image(systemName: "arrow.clockwise")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(MobileTheme.secondary)
                        .frame(width: 28, height: 28)
                        .background(MobileTheme.badge, in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(NSLocalizedString("刷新局域网设备", comment: ""))
            }

            if lanDiscovery.devices.isEmpty {
                Text(session.hasNetworkConsent
                     ? (lanDiscovery.isScanning
                        ? NSLocalizedString("正在搜索同一局域网内的电脑…", comment: "")
                        : NSLocalizedString("未发现局域网设备", comment: ""))
                     : NSLocalizedString("授权网络权限后可自动发现局域网设备", comment: ""))
                    .font(.caption)
                    .foregroundStyle(MobileTheme.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.vertical, 2)
            } else {
                VStack(spacing: 0) {
                    ForEach(Array(lanDiscovery.devices.enumerated()), id: \.element.id) { index, device in
                        let hasSaved = session.savedCredential(for: device.endpoint) != nil
                            || session.remembersPassword(for: device.endpoint)
                        Button {
                            connectOrPromptForPassword(for: device.endpoint, viewOnly: session.connectViewOnly)
                        } label: {
                            HStack(spacing: 10) {
                                Image(systemName: lanPlatformSymbol(device.platform))
                                    .font(.system(size: 16, weight: .medium))
                                    .foregroundStyle(MobileTheme.secondary)
                                    .frame(width: 28, height: 28)
                                    .background(MobileTheme.placeholderSurface,
                                                in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                                    .accessibilityHidden(true)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(device.hostName)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(MobileTheme.ink)
                                        .lineLimit(1)
                                    Text(device.endpoint)
                                        .font(.caption.monospacedDigit())
                                        .foregroundStyle(MobileTheme.secondary)
                                        .lineLimit(1)
                                }
                                Spacer(minLength: 4)
                                if hasSaved {
                                    Image(systemName: "key.fill")
                                        .font(.system(size: 11, weight: .semibold))
                                        .foregroundStyle(MobileTheme.secondary)
                                        .accessibilityLabel(NSLocalizedString("已保存密码", comment: ""))
                                }
                                Image(systemName: "chevron.right")
                                    .font(.system(size: 11, weight: .semibold))
                                    .foregroundStyle(MobileTheme.secondary.opacity(0.7))
                                    .accessibilityHidden(true)
                            }
                            .padding(.vertical, 8)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .disabled(session.isConnecting)
                        if index < lanDiscovery.devices.count - 1 {
                            Divider()
                        }
                    }
                }
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .background(MobileTheme.surface,
                    in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(MobileTheme.hairline, lineWidth: 1)
        }
        .shadow(color: colorScheme == .dark ? .clear : .black.opacity(0.04), radius: 12, y: 4)
    }

    private var recentGroupPicker: some View {
        let all = NSLocalizedString("全部设备", comment: "")
        let ungrouped = NSLocalizedString("未分组", comment: "")
        let selected = groupFilter.map { $0.isEmpty ? ungrouped : $0 } ?? all
        return Menu {
            Picker(NSLocalizedString("分组", comment: ""), selection: $groupFilter) {
                Text(all).tag(nil as String?)
                Text(ungrouped).tag(Optional(""))
                ForEach(recentGroups, id: \.self) { group in
                    Text(verbatim: group).tag(Optional(group))
                }
            }
            .pickerStyle(.inline)
            if !recentGroups.isEmpty {
                Divider()
                Menu {
                    ForEach(recentGroups, id: \.self) { name in
                        Button { groupToDelete = (name, session.history) } label: { Text(verbatim: name) }
                    }
                } label: {
                    Label(NSLocalizedString("删除分组", comment: ""), systemImage: "trash")
                }
            }
        } label: {
            HStack(spacing: 4) {
                Text(verbatim: selected).lineLimit(1)
                Image(systemName: "chevron.up.chevron.down")
                    .font(.caption2.weight(.semibold))
            }
            .font(.subheadline)
            .foregroundStyle(.tint)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .accessibilityLabel(NSLocalizedString("分组", comment: ""))
        .accessibilityValue(Text(verbatim: selected))
    }

    @ViewBuilder
    private func recentConnectionsPanel(windowWidth: CGFloat, isWide: Bool) -> some View {
        let connections = orderedRecentConnections
        let scrollIndicatorGutter: CGFloat = 8
        let title = Text(NSLocalizedString("最近连接", comment: "")).font(.title3.bold())
        let grid = LazyVGrid(columns: recentConnectionColumns(windowWidth: windowWidth), spacing: 12) {
            ForEach(connections) { connection in
                RecentConnectionCard(
                    connection: connection,
                    thumbnail: session.thumbnailImage(for: connection),
                    online: session.isRecentConnectionOnline(connection),
                    lanMatched: lanDiscovery.match(recent: connection) != nil,
                    connect: { connectOrPromptForPassword(for: connection.remoteID, viewOnly: session.connectViewOnly) },
                    watch: { connectOrPromptForPassword(for: connection.remoteID, viewOnly: true) },
                    wake: {
                        if session.hasNetworkConsent { wakeDevice = connection }
                        else { session.showPrivacyNotice() }
                    },
                    rename: { session.editRecentConnection(connection.id, alias: $0) },
                    editGroups: { groupDevice = connection },
                    editPassword: { passwordEdit = RecentPasswordEdit(device: connection, history: session.history, lock: $0) },
                    delete: {
                        session.removeRecentConnection(connection)
                    }
                )
            }
        }
        VStack(alignment: .leading, spacing: 14) {
            if session.recentConnections.isEmpty {
                title
            } else {
                let count = Text(String(format: NSLocalizedString("%1$@ 台设备", comment: ""), String(connections.count)))
                    .font(.caption)
                    .foregroundStyle(MobileTheme.secondary)
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline) {
                        title
                        Spacer(minLength: 8)
                        count
                        recentGroupPicker
                    }
                    VStack(alignment: .trailing, spacing: 4) {
                        HStack(alignment: .firstTextBaseline) {
                            title
                            Spacer(minLength: 8)
                            count
                        }
                        recentGroupPicker
                    }
                }
            }
            if isWide {
                Divider()
            }

            if session.recentConnections.isEmpty {
                VStack(spacing: 10) {
                    Image(systemName: "clock.arrow.circlepath")
                        .font(.system(size: 30, weight: .medium))
                        .foregroundStyle(.tertiary)
                    Text(NSLocalizedString("还没有连接记录", comment: ""))
                        .font(.headline)
                    Text(NSLocalizedString("成功连接后，这里会显示远端桌面的缩略图。", comment: ""))
                        .font(.footnote)
                        .foregroundStyle(MobileTheme.secondary)
                        .multilineTextAlignment(.center)
                }
                .padding(.vertical, isWide ? 0 : 28)
                .frame(maxWidth: .infinity, maxHeight: isWide ? .infinity : nil)
            } else if connections.isEmpty {
                Text(NSLocalizedString("该分组暂无近期连接", comment: ""))
                    .foregroundStyle(MobileTheme.secondary)
                    .padding(.vertical, isWide ? 0 : 28)
                    .frame(maxWidth: .infinity, maxHeight: isWide ? .infinity : nil)
            } else if isWide {
                ScrollView(.vertical) {
                    grid
                        .padding(.bottom, 2)
                        .padding(.horizontal, scrollIndicatorGutter)
                }
                // Let the indicator use the panel padding without narrowing the cards.
                .padding(.horizontal, -scrollIndicatorGutter)
            } else {
                grid.padding(.bottom, 2)
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, maxHeight: isWide ? .infinity : nil, alignment: .top)
        .background(MobileTheme.surface)
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(MobileTheme.edge(0.35), lineWidth: 1)
        }
    }

    private var connectionProgressOverlay: some View {
        ZStack {
            Color.clear
                .ignoresSafeArea()
                .contentShape(Rectangle())
                .onTapGesture { }

            VStack(spacing: 0) {
                VStack(spacing: 14) {
                    ProgressView()
                        .controlSize(.large)
                        .tint(connectionAccent)

                    VStack(spacing: 6) {
                        Text(NSLocalizedString("正在连接", comment: ""))
                            .font(.title3.weight(.semibold))
                            .foregroundStyle(MobileTheme.ink)
                        Text(session.connectionStatus)
                            .font(.subheadline)
                            .foregroundStyle(MobileTheme.secondary)
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                            .frame(minHeight: 36)
                    }
                }
                .padding(.horizontal, 26)
                .padding(.top, 24)
                .padding(.bottom, 20)

                Divider()

                Button(role: .cancel, action: session.disconnect) {
                    Text(NSLocalizedString("取消连接", comment: ""))
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(MobileTheme.error)
                        .frame(maxWidth: .infinity)
                        .frame(height: 46)
                }
                .buttonStyle(.plain)
            }
            .frame(width: 292)
            .background(MobileTheme.surface,
                        in: RoundedRectangle(cornerRadius: 24,
                                             style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 24, style: .continuous)
                    .stroke(MobileTheme.edge(0.24), lineWidth: 0.8)
            }
            .shadow(color: .black.opacity(0.22), radius: 28, y: 10)
        }
        .transition(.opacity.combined(with: .scale(scale: 0.96)))
    }

    private func connectOrPromptForPassword(for identifier: String, viewOnly: Bool, replacement: String? = nil) {
        guard !passwordPromptVisible, session.canStartConnection else { return }
        guard session.hasNetworkConsent else {
            remoteIDFocused = false
            session.showPrivacyNotice()
            return
        }
        let trimmed = identifier.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            remoteIDFocused = true
            return
        }
        remoteIDFocused = false
        guard let target = session.connectionTarget(trimmed) else { return }
        if replacement == nil {
            if target.range(of: "^[0-9]{9}$", options: .regularExpression) != nil,
               let peer = lanDiscovery.match(deviceID: target) {
                let lanSaved = session.savedCredential(for: peer.endpoint)
                let idSaved = session.savedCredential(for: target)
                if let saved = lanSaved ?? idSaved {
                    let expectedLanKey = session.recentConnections.first(where: { $0.id == peer.endpoint })?.boundFingerprint ?? ""
                    session.connectPreferringLan(
                        target: target,
                        lanEndpoint: peer.endpoint,
                        expectedLanKey: expectedLanKey,
                        password: saved,
                        rememberPassword: true,
                        viewOnly: viewOnly,
                        saved: true
                    )
                    return
                }
            } else if target.contains(":"),
                      let recent = session.recentConnections.first(where: { $0.id == target }),
                      let peer = lanDiscovery.match(recent: recent),
                      peer.endpoint.caseInsensitiveCompare(target) != .orderedSame,
                      let saved = session.savedCredential(for: target) {
                session.remoteID = peer.endpoint
                session.connect(password: saved, rememberPassword: true, viewOnly: viewOnly, saved: true, replacement: recent.boundFingerprint)
                return
            }
        }
        session.remoteID = target
        if replacement == nil, let saved = session.savedCredential(for: target) {
            session.connect(password: saved, rememberPassword: true, viewOnly: viewOnly, saved: true)
            return
        }
        replacementKey = replacement
        promptViewOnly = viewOnly
        promptRemoteID = target
        promptPassword = ""
        promptRememberPassword = session.remembersPassword(for: target)
        passwordPromptVisible = true
    }

    private func formatRemoteID(_ value: String) -> String {
        guard value.count <= 9, value.allSatisfy({ $0.isNumber }) else { return value }
        let digits = Array(value)
        return stride(from: 0, to: digits.count, by: 3)
            .map { start in
                String(digits[start..<min(start + 3, digits.count)])
            }
            .joined(separator: " ")
    }
}

private struct ConnectionModeToggleStyle: ToggleStyle {
    func makeBody(configuration: Configuration) -> some View {
        Button { configuration.isOn.toggle() } label: {
            HStack(spacing: 7) {
                configuration.label
                Capsule()
                    .fill(configuration.isOn ? MobileTheme.switchOn : MobileTheme.switchOff)
                    .frame(width: 34, height: 20)
                    .overlay(alignment: configuration.isOn ? .trailing : .leading) {
                        Circle().fill(.white).padding(2)
                    }
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityRepresentation {
            Toggle(isOn: configuration.$isOn) { configuration.label }.toggleStyle(.switch)
        }
    }
}

private struct WakeEditor: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject var session: RemoteSessionModel
    let device: RecentConnection
    let scope: ConnectionHistory
    let connect: () -> Void
    @State private var mac = ""
    @State private var ip = ""
    @State private var proxy = ""
    @State private var automatic = false
    @State private var status = ""
    @State private var action = ""

    private struct Response: Decodable {
        let token: Int
        let status: String
        let busy: Bool
        let ready: Bool
        let saved: Bool
        let mac: String?
        let ip: String?
        let proxy: String?
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("MAC", text: $mac).textInputAutocapitalization(.characters)
                    TextField("IPv4", text: $ip).keyboardType(.numbersAndPunctuation)
                } header: {
                    Text(verbatim: device.displayName + " · " + device.id)
                } footer: {
                    if proxy.isEmpty { Text("在 iOS 上发送唤醒包需要允许访问本地网络，且应用签名须具备组播权限。") }
                }
                .listRowBackground(MobileTheme.surface)
                if !device.id.contains(":") {
                    Section {
                        TextField("ID", text: $proxy).keyboardType(.numberPad)
                    } header: { Text("唤醒代理 ID（留空则本地发送）") }
                    .listRowBackground(MobileTheme.surface)
                }
                Section {
                    Toggle("上线后自动连接", isOn: $automatic)
                    if !status.isEmpty {
                        Text(verbatim: NSLocalizedString(status, comment: "")).foregroundStyle(.secondary)
                    }
                    Button("远程开机") { action = "start" }
                }
                .listRowBackground(MobileTheme.surface)
            }
            .mobileListBackground()
            .disabled(!action.isEmpty)
            .autocorrectionDisabled()
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("远程开机")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") { action = "save" }.disabled(!action.isEmpty)
                }
            }
        }
        .onAppear {
            mac = device.wake?.mac ?? ""
            ip = device.wake?.ip ?? ""
            proxy = device.wake?.proxy ?? ""
        }
        .onValueChange(of: scenePhase) { phase in if phase == .background { dismiss() } }
        .task(id: action) {
            guard !action.isEmpty else { return }
            await run()
        }
    }

    @MainActor private func run() async {
        defer { action = "" }
        let token = Int.random(in: 1...Int.max)
        var operation = action
        while !Task.isCancelled && session.hasNetworkConsent && session.history == scope {
            let command: [String: Any] = [
                "token": token, "action": operation, "id": device.id,
                "mac": mac.trimmingCharacters(in: .whitespacesAndNewlines),
                "ip": ip.trimmingCharacters(in: .whitespacesAndNewlines),
                "proxy": proxy.trimmingCharacters(in: .whitespacesAndNewlines),
                "online": session.isRecentConnectionOnline(device)
            ]
            guard let data = try? JSONSerialization.data(withJSONObject: command) else { return }
            let reply: Data = await withCheckedContinuation { continuation in
                session.bridge.wake(data) { continuation.resume(returning: $0) }
            }
            guard !Task.isCancelled, session.hasNetworkConsent, session.history == scope else { return }
            guard let result = try? JSONDecoder().decode(Response.self, from: reply), result.token == token else {
                status = "代理不可用，请检查授权和服务端版本。"
                return
            }
            if result.saved, let address = result.mac, let ipv4 = result.ip {
                let profile = WakeProfile(mac: address, ip: ipv4, proxy: result.proxy)
                guard session.saveWake(profile, for: device.id, in: scope) else {
                    status = "保存失败，请重试"
                    return
                }
                if operation == "save" { dismiss(); return }
                if result.busy { session.refreshAfterWake(device.id) }
            }
            status = result.status
            if result.ready && automatic && scenePhase == .active { connect(); dismiss(); return }
            if !result.busy { return }
            operation = "poll"
            do { try await Task.sleep(nanoseconds: 1_000_000_000) } catch { return }
        }
    }
}

private struct RecentConnectionCard: View {
    let connection: RecentConnection
    let thumbnail: UIImage?
    let online: Bool
    var lanMatched: Bool = false
    let connect: () -> Void
    let watch: () -> Void
    let wake: () -> Void
    let rename: (String) -> Void
    let editGroups: () -> Void
    let editPassword: (Bool) -> Void
    let delete: () -> Void
    @State private var renaming = false
    @State private var nameDraft = ""

    private var platformSymbol: String {
        switch connection.platform {
        case .windows: return "display"
        case .macos: return "laptopcomputer"
        case .linux: return "terminal"
        case .ios: return "iphone"
        case .unknown, .android, .harmonyos: return "desktopcomputer"
        }
    }

    var body: some View {
        Button(action: connect) { connectionLabel }
            .buttonStyle(PressScaleButtonStyle())
            .contextMenu { actions }
            .overlay(alignment: .topTrailing) {
                // The system animates the menu label. Keep the visible capsule on the card.
                moreActionsLabel
                    .accessibilityHidden(true)
                    .overlay {
                        Menu { actions } label: {
                            Color.clear.contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(NSLocalizedString("更多操作", comment: ""))
                    }
            }
            .background(MobileTheme.surface)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .strokeBorder(MobileTheme.hairline, lineWidth: 1)
                    .allowsHitTesting(false)
            }
            .alert(NSLocalizedString("修改名称", comment: ""), isPresented: $renaming) {
                TextField(connection.hostName, text: $nameDraft)
                Button(NSLocalizedString("取消", comment: ""), role: .cancel) {}
                Button(NSLocalizedString("保存", comment: "")) { rename(nameDraft) }
            } message: {
                Text(connection.remoteID.contains(":") ? connection.remoteID : "ID \(connection.remoteID)")
            }
    }

    private var connectionLabel: some View {
        VStack(alignment: .leading, spacing: 0) {
            ZStack {
                if let thumbnail {
                    Image(uiImage: thumbnail)
                        .resizable()
                        .scaledToFill()
                } else {
                    MobileTheme.placeholderSurface
                    VStack(spacing: 6) {
                        Image(systemName: platformSymbol)
                            .font(.system(size: 26, weight: .light))
                            .foregroundStyle(MobileTheme.secondary)
                            .accessibilityHidden(true)
                        Text(connection.platform.displayName)
                            .font(.footnote.weight(.medium))
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                            .foregroundStyle(MobileTheme.secondary)
                    }
                    .padding(8)
                    .accessibilityLabel(String(format: NSLocalizedString("被控端平台：%1$@", comment: ""), String(describing: connection.platform.displayName)))
                }
            }
            .frame(maxWidth: .infinity)
            .aspectRatio(16 / 9, contentMode: .fit)
            .clipped()

            VStack(alignment: .leading, spacing: 3) {
                Text(connection.displayName)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(MobileTheme.ink)
                    .lineLimit(1)
                if !connection.groups.isEmpty {
                    Text(connection.groups.joined(separator: " · "))
                        .font(.caption2)
                        .foregroundStyle(MobileTheme.secondary)
                        .lineLimit(1)
                }
                HStack(spacing: 5) {
                    Text(connection.remoteID.contains(":") ? connection.remoteID : "ID \(connection.remoteID)")
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(MobileTheme.secondary)
                        .lineLimit(1)
                    Spacer(minLength: 4)
                    if connection.remembersPassword {
                        Image(systemName: "key.fill")
                            .font(.system(size: 9, weight: .semibold))
                            .foregroundStyle(MobileTheme.secondary)
                            .accessibilityLabel(NSLocalizedString("已保存密码", comment: ""))
                    }
                    if lanMatched || !connection.remoteID.contains(":") {
                        Circle()
                            .fill(lanMatched ? MobileTheme.accent : online ? MobileTheme.statusGreen : MobileTheme.secondary.opacity(0.45))
                            .frame(width: 6, height: 6)
                            .accessibilityHidden(true)
                    }
                    Text(lanMatched ? NSLocalizedString("局域网", comment: "") : connection.remoteID.contains(":") ? "IP" : online ? NSLocalizedString("在线", comment: "") : NSLocalizedString("离线", comment: ""))
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(lanMatched ? MobileTheme.accent : online ? MobileTheme.success : MobileTheme.secondary)
                        .accessibilityLabel(lanMatched ? NSLocalizedString("局域网", comment: "") : connection.remoteID.contains(":") ? "IP" : online ? NSLocalizedString("在线", comment: "") : NSLocalizedString("离线", comment: ""))
                }
            }
            .padding(10)
        }
        .contentShape(Rectangle())
    }

    private var moreActionsLabel: some View {
        Image(systemName: "ellipsis")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(Color(uiColor: .label))
            .padding(.horizontal, 6)
            .frame(minWidth: 26, minHeight: 17)
            .background(MobileTheme.badge, in: Capsule())
            .overlay { Capsule().strokeBorder(MobileTheme.separator, lineWidth: 0.75) }
            .frame(minWidth: 44, minHeight: 44)
    }

    @ViewBuilder private var actions: some View {
        Button(action: watch) { Label(NSLocalizedString("仅观看", comment: ""), systemImage: "play.fill") }
        Button(action: wake) { Label(NSLocalizedString("远程开机", comment: ""), systemImage: "power") }
        Button {
            nameDraft = connection.displayName
            renaming = true
        } label: { Label(NSLocalizedString("修改名称", comment: ""), systemImage: "pencil") }
        Button(action: editGroups) { Label(NSLocalizedString("修改分组", comment: ""), systemImage: "folder") }
        Button { editPassword(false) } label: { Label("修改连接密码", systemImage: "key") }
        if connection.platform == .windows || connection.platform == .unknown {
            Button { editPassword(true) } label: { Label("修改锁屏密码", systemImage: "lock") }
        }
        Button(role: .destructive, action: delete) {
            Label(NSLocalizedString("删除记录", comment: ""), systemImage: "trash")
        }
    }
}

private struct RecentPasswordEdit: Identifiable {
    let device: RecentConnection
    let history: ConnectionHistory
    let lock: Bool
    var id: String { device.id }
}

private struct RecentPasswordEditor: View {
    let device: RecentConnection
    let lock: Bool
    let save: (String, Bool) -> String?
    @Environment(\.dismiss) private var dismiss
    @State private var password = ""
    @State private var blank = false
    @State private var error: String?

    private var title: LocalizedStringKey { lock ? "修改锁屏密码" : "修改连接密码" }
    private var placeholder: LocalizedStringKey { lock ? "Windows 账号密码" : "访问密码" }

    private var hint: LocalizedStringKey {
        if lock {
            return device.remembersPassword ? "保存在本机，供解锁此设备上的账号时使用。" : "下次连接时请勾选「保存密码」，才能使用锁屏密码。"
        }
        return device.id.contains(":") ? "访问密码必须为 6 位英文字母或数字，区分大小写。" : "请输入 1–6 位英文字母或数字密码"
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    SecureField(placeholder, text: $password)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                        .disabled(blank)
                        .onValueChange(of: password) { _ in error = nil }
                    if lock && device.platform == .windows {
                        Toggle("此账号未设置密码", isOn: $blank)
                            .onValueChange(of: blank) {
                                if $0 { password = "" }
                                error = nil
                            }
                    }
                } header: {
                    Text("\(device.displayName) · \(device.id)").textCase(nil)
                } footer: {
                    if let error { Text(error).foregroundStyle(.red) }
                    else { Text(hint) }
                }
                .listRowBackground(MobileTheme.surface)
            }
            .mobileListBackground()
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        error = save(password, blank)
                        if error == nil { dismiss() }
                    }.disabled(!blank && password.isEmpty)
                }
            }
        }
        .onDisappear { password = "" }
    }
}

private struct RecentGroupEditor: View {
    let device: RecentConnection
    let groups: [String]
    let save: ([String]) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var selected: Set<String>
    @State private var newGroup = ""

    init(device: RecentConnection, groups: [String], save: @escaping ([String]) -> Void) {
        self.device = device
        self.groups = groups
        self.save = save
        _selected = State(initialValue: Set(device.groups))
    }

    private var trimmedGroup: String { newGroup.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach([""] + groups, id: \.self) { group in
                        let checked = group.isEmpty ? selected.isEmpty && trimmedGroup.isEmpty : selected.contains(group)
                        Button {
                            if group.isEmpty { selected.removeAll(); newGroup = "" }
                            else if selected.contains(group) { selected.remove(group) }
                            else { selected.insert(group) }
                        } label: {
                            HStack {
                                Text(group.isEmpty ? NSLocalizedString("未分组", comment: "") : group)
                                    .foregroundStyle(MobileTheme.ink)
                                Spacer()
                                if checked { Image(systemName: "checkmark") }
                            }
                        }
                        .accessibilityAddTraits(checked ? .isSelected : [])
                    }
                    TextField(NSLocalizedString("新建分组（可选）", comment: ""), text: $newGroup)
                } header: {
                    Text("\(device.displayName) · ID \(device.id)").textCase(nil)
                }
                .listRowBackground(MobileTheme.surface)
            }
            .mobileListBackground()
            .navigationTitle(NSLocalizedString("修改分组", comment: ""))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(NSLocalizedString("取消", comment: "")) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(NSLocalizedString("保存", comment: "")) {
                        if !trimmedGroup.isEmpty { selected.insert(trimmedGroup) }
                        save(Array(selected))
                        dismiss()
                    }
                }
            }
        }
    }
}

private struct PasswordPromptView: View {
    let remoteID: String
    @Binding var password: String
    @Binding var rememberPassword: Bool
    let connect: () -> Void

    @Environment(\.dismiss) private var dismiss
    @FocusState private var passwordFocused: Bool
    @State private var passwordVisible = false

    var body: some View {
        let content = VStack(alignment: .leading, spacing: 18) {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text(NSLocalizedString("连接远程桌面", comment: ""))
                        .font(.title2.bold())
                    Text(remoteID.contains(":") ? remoteID : String(format: NSLocalizedString("对端 ID  %1$@", comment: ""), remoteID))
                        .font(.subheadline.monospacedDigit())
                        .foregroundStyle(MobileTheme.secondary)
                }
                Spacer()
                Button {
                    dismiss()
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.title2)
                        .foregroundStyle(MobileTheme.secondary)
                }
                .accessibilityLabel(NSLocalizedString("关闭", comment: ""))
            }

            HStack(spacing: 10) {
                Group {
                    let placeholder = NSLocalizedString(remoteID.contains(":") ? "6 位密码或 8 位邀请码" : "访问密码", comment: "")
                    let prompt = Text(placeholder).foregroundColor(MobileTheme.placeholder)
                    if passwordVisible {
                        TextField(placeholder, text: $password, prompt: prompt)
                    } else {
                        SecureField(placeholder, text: $password, prompt: prompt)
                    }
                }
                .keyboardType(.asciiCapable)
                .textContentType(.password)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .focused($passwordFocused)

                Button {
                    passwordVisible.toggle()
                } label: {
                    Image(systemName: passwordVisible ? "eye.slash" : "eye")
                        .foregroundStyle(MobileTheme.secondary)
                }
                .accessibilityLabel(passwordVisible ? NSLocalizedString("隐藏密码", comment: "") : NSLocalizedString("显示密码", comment: ""))
            }
            .padding(.horizontal, 13)
            .frame(height: 50)
            .background(MobileTheme.passwordInput,
                        in: RoundedRectangle(cornerRadius: 10,
                                             style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .stroke(passwordFocused ? MobileTheme.accent : MobileTheme.edge(0.5), lineWidth: passwordFocused ? 2 : 1)
            }

            Toggle(isOn: $rememberPassword) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(NSLocalizedString("保存密码", comment: ""))
                        .font(.subheadline.weight(.semibold))
                    Text(NSLocalizedString("密码将安全保存在本机 Keychain 中", comment: ""))
                        .font(.caption)
                        .foregroundStyle(MobileTheme.secondary)
                }
            }

            Button {
                if remoteID.contains(":") {
                    password = Self.normalizedDirectPassword(password)
                }
                connect()
            } label: {
                Text(NSLocalizedString("连接", comment: ""))
                    .font(.headline)
                    .frame(maxWidth: .infinity)
                    .frame(height: 48)
            }
            .disabled(remoteID.contains(":") && !Self.isValidDirectPassword(password))
            .buttonStyle(.borderedProminent)
            .tint(Color(uiColor: MobileTheme.primaryFill))
            .buttonBorderShape(.roundedRectangle(radius: 10))
        }
        .padding(22)

        ViewThatFits(in: .vertical) {
            content.fixedSize(horizontal: false, vertical: true)
            ScrollView { content }
        }
        .background(MobileTheme.canvas.ignoresSafeArea())
        .onAppear {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) {
                passwordFocused = true
            }
        }
    }

    /// 清洗直连密码或 4-4 邀请码中的连字符与空白字符。
    fileprivate static func normalizedDirectPassword(_ raw: String) -> String {
        raw.replacingOccurrences(of: "-", with: "")
            .replacingOccurrences(of: " ", with: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// 兼容 6 位固定密码或 8 位临时邀请码（含 4-4 连字符格式）。
    private static func isValidDirectPassword(_ raw: String) -> Bool {
        let cleaned = normalizedDirectPassword(raw)
        return cleaned.range(of: "^[A-Za-z0-9]{6}$|^[A-Za-z0-9]{8}$", options: .regularExpression) != nil
    }
}

private struct DevicePairingView: View {
    let deviceID: String
    @State private var info: [String: String]?
    @State private var copied = false

    var body: some View {
        Form {
            Section {
                Text(NSLocalizedString("将配对信息添加到被控端的可信设备列表，并核对指纹。", comment: ""))
                if let info, let fingerprint = info["fingerprint"], let pairing = info["pairing"] {
                    Text(fingerprint.enumerated().map { index, character in
                        (index > 0 && index % 4 == 0 ? " " : "") + String(character)
                    }.joined()).font(.footnote.monospacedDigit()).textSelection(.enabled)
                    Button(NSLocalizedString("复制配对信息", comment: "")) {
                        UIPasteboard.general.setItems([["public.utf8-plain-text": pairing]], options: [.localOnly: true])
                        copied = true
                    }
                    if copied { Text(NSLocalizedString("配对信息已复制。", comment: "")).foregroundStyle(MobileTheme.secondary) }
                } else {
                    Text(NSLocalizedString("安全存储不可用，请解锁设备后重试", comment: "")).foregroundStyle(MobileTheme.warning)
                    Button(NSLocalizedString("重试", comment: "")) { load() }
                }
            }
            .listRowBackground(MobileTheme.surface)
        }
        .mobileListBackground()
        .navigationTitle(NSLocalizedString("本机配对信息", comment: ""))
        .navigationBarTitleDisplayMode(.inline)
        .task { load() }
    }
    private func load() { info = CrossDeskRTCBridge.deviceTrustInfo(forDeviceID: deviceID); copied = false }
}

struct SettingsSegments: UIViewRepresentable {
    let labels: [String]
    let selectedIndex: Int?
    var forcedDark: Bool = false
    let select: (Int) -> Void

    func makeUIView(context: Context) -> Control {
        let control = Control()
        control.applyStyle()
        return control
    }

    func updateUIView(_ control: Control, context: Context) {
        control.select = select
        if control.forcedDark != forcedDark {
            control.forcedDark = forcedDark
            control.applyStyle()
        }
        control.setLabels(labels)
        let index = selectedIndex ?? UISegmentedControl.noSegment
        if control.selectedSegmentIndex != index { control.selectedSegmentIndex = index }
        control.isEnabled = context.environment.isEnabled
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: Control, context: Context) -> CGSize? {
        guard let width = proposal.width, width.isFinite else { return nil }
        return CGSize(width: width, height: uiView.intrinsicContentSize.height)
    }

    final class Control: UISegmentedControl {
        private var labels: [String] = []
        private var minimumWidthForEqualSegments: CGFloat = 0
        var select: ((Int) -> Void)?
        var forcedDark = false

        // 深色玻璃浮层内强制固定深色外观，避免浅色系统 trait 解析为黑字/白底。
        func applyStyle() {
            overrideUserInterfaceStyle = forcedDark ? .dark : .unspecified
            if forcedDark {
                backgroundColor = UIColor(white: 1, alpha: 0.10)
                selectedSegmentTintColor = UIColor(red: 0x2C / 255, green: 0x2C / 255, blue: 0x34 / 255, alpha: 1)
                setTitleTextAttributes([
                    .foregroundColor: UIColor.white,
                    .font: UIFont.systemFont(ofSize: 13, weight: .semibold)
                ], for: .selected)
                setTitleTextAttributes([
                    .foregroundColor: UIColor(red: 0xED / 255, green: 0xED / 255, blue: 0xEF / 255, alpha: 0.86),
                    .font: UIFont.systemFont(ofSize: 13, weight: .regular)
                ], for: .normal)
            } else {
                backgroundColor = MobileTheme.dynamic(0x000000, 0xFFFFFF, lightAlpha: 0.05, darkAlpha: 0.06)
                selectedSegmentTintColor = MobileTheme.dynamic(0xFFFFFF, 0x282830)
                setTitleTextAttributes([
                    .foregroundColor: MobileTheme.dynamic(0x1D1D1F, 0xEDEDEF),
                    .font: UIFont.systemFont(ofSize: 13, weight: .medium)
                ], for: .selected)
                setTitleTextAttributes([
                    .foregroundColor: MobileTheme.dynamic(0x6E6E73, 0x9898A0),
                    .font: UIFont.systemFont(ofSize: 13, weight: .regular)
                ], for: .normal)
            }
        }

        func setLabels(_ titles: [String]) {
            guard labels != titles else { return }
            labels = titles
            removeAllSegments()
            for (index, title) in titles.enumerated() {
                let action = UIAction(title: title) { [weak self] _ in self?.select?(index) }
                insertSegment(action: action, at: index, animated: false)
            }
            apportionsSegmentWidthsByContent = false
            minimumWidthForEqualSegments = intrinsicContentSize.width
            setNeedsLayout()
        }

        override func layoutSubviews() {
            // Keep equal segments unless a localized title needs more room.
            let fitTitles = bounds.width < minimumWidthForEqualSegments
            if apportionsSegmentWidthsByContent != fitTitles { apportionsSegmentWidthsByContent = fitTitles }
            super.layoutSubviews()
        }
    }
}

private struct PencilShortcutSettings: View {
    @StateObject private var store = RemoteShortcutStore()
    @State private var managingShortcuts = false

    var body: some View {
        Section {
            Picker(NSLocalizedString("双击笔身", comment: ""), selection: $store.pencilDoubleTapID) {
                ForEach(store.pencilShortcuts) { item in
                    Text(verbatim: "\(item.title) (\(item.chord))").tag(item.id)
                }
                Text(NSLocalizedString("无操作", comment: "")).tag("")
            }
            Button(NSLocalizedString("管理快捷键", comment: "")) { managingShortcuts = true }
                .sheet(isPresented: $managingShortcuts) {
                    RemoteShortcutManager(store: store, platform: "windows")
                }
        } header: {
            Text("Apple Pencil")
        } footer: {
            Text(NSLocalizedString("双击笔身仅在连接支持原生笔输入的 Windows 电脑时生效。", comment: ""))
        }
        .listRowBackground(MobileTheme.surface)
    }
}

private struct ServerSettingsView: View {
    @AppStorage(ThemeMode.preference) private var themeMode = ThemeMode.system
    @EnvironmentObject private var appUpdates: AppUpdateChecker
    @ObservedObject var session: RemoteSessionModel
    @ObservedObject private var pictureInPicture: RemotePictureInPicture
    @State private var profileDeviceID = ""
    @State private var serverConfigurationExpanded = false
    @State private var usesCustomServer: Bool
    @State private var customServerHost: String
    @State private var proxyRemoteSession: Bool
    @State private var proxyAddress: String
    @State private var customServerPort: String
    @State private var serverConfigurationError: String?
    @FocusState private var focusedServerField: ServerField?

    @State private var toggleHelp: String?
    private let qualityTitles = [NSLocalizedString("低", comment: ""), NSLocalizedString("中", comment: ""),
                                 NSLocalizedString("高", comment: "")]

    private func settingsToggle(_ title: String, isOn: Binding<Bool>, help: String) -> some View {
        HStack(spacing: 8) {
            Toggle(title, isOn: isOn)
            Button {
                toggleHelp = help
            } label: {
                Image(systemName: "info.circle")
                    .font(.body)
                    .foregroundStyle(MobileTheme.secondary)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("\(title) \(NSLocalizedString("说明", comment: ""))")
            .accessibilityHint(Text(help))
        }
    }

    private enum ServerField: Hashable {
        case host, port, proxy
    }

    init(session: RemoteSessionModel) {
        self.session = session
        self.pictureInPicture = session.pictureInPicture
        _proxyRemoteSession = State(initialValue: session.proxyRemoteSession)
        _proxyAddress = State(initialValue: session.signalingProxy)
        let server = session.customServer
        _usesCustomServer = State(initialValue: server != nil)
        _customServerHost = State(initialValue: server?.host ?? "")
        _customServerPort = State(initialValue: server.map { String($0.signalPort) } ?? "")
    }

    private var profileKey: String? { session.profileKey(for: profileDeviceID) }
    private var profile: Binding<MobileSessionPreferences> {
        Binding(get: { session.devicePreferences(for: profileKey) ?? .global },
                set: { session.savePreferences($0, for: profileKey) })
    }

    @ViewBuilder private var sessionSettings: some View {
        Section(NSLocalizedString("键盘", comment: "")) {
            Toggle(NSLocalizedString("点击输入框自动弹出键盘", comment: ""), isOn: profile.autoKeyboard)
        }
        .listRowBackground(MobileTheme.surface)
        Section {
            Toggle(NSLocalizedString("双向自动同步文本剪贴板", comment: ""), isOn: profile.clipboardSync)
        } header: {
            Text(NSLocalizedString("剪贴板", comment: ""))
        } footer: {
            Text(NSLocalizedString("默认关闭。开启后返回前台会发送新复制的文本，远端复制的文本会覆盖本机剪贴板。", comment: ""))
        }
        .listRowBackground(MobileTheme.surface)
        Section(NSLocalizedString("鼠标控制", comment: "")) {
            Toggle(NSLocalizedString("游戏模式", comment: ""), isOn: profile.gameMode)
            Toggle(NSLocalizedString("原生触控", comment: ""), isOn: profile.nativeTouch)
            Picker(NSLocalizedString("控制模式", comment: ""), selection: profile.mouseControlMode) {
                ForEach(MouseControlMode.allCases) { mode in
                    Text(mode.title).tag(mode)
                }
            }
            Text(NSLocalizedString("单指轻点左击，滑动移动光标，长按后拖动。双指轻点右击，滑动滚动，捏合缩放。放大后三指平移画面。", comment: "")).font(.footnote).foregroundStyle(MobileTheme.secondary)
            Picker(NSLocalizedString("虚拟鼠标", comment: ""), selection: profile.virtualMouseVisible) {
                Text(NSLocalizedString("显示", comment: "")).tag(true)
                Text(NSLocalizedString("隐藏", comment: "")).tag(false)
            }
            Toggle(NSLocalizedString("固定虚拟鼠标指针", comment: ""), isOn: profile.fixedMousePointer)
            Toggle(NSLocalizedString("虚拟鼠标按键跟随指针", comment: ""), isOn: profile.mouseBarFollowsPointer)
            Toggle(NSLocalizedString("翻转滚轮方向", comment: ""), isOn: profile.invertWheel)
        }
        .listRowBackground(MobileTheme.surface)
        let panTitle = NSLocalizedString("光标贴边时画面行为", comment: "")
        let panHelp = NSLocalizedString("双指滚动远程页面。放大后可用三指拖动画面。", comment: "")
        Section {
            Picker(panTitle, selection: profile.fixedPicture) {
                Text(NSLocalizedString("自动平移", comment: "")).tag(false)
                Text(NSLocalizedString("保持原位", comment: "")).tag(true)
            }
            .pickerStyle(.segmented)
            .accessibilityHint(Text(panHelp))
        } header: {
            Text(panTitle).onLongPressGesture { toggleHelp = panHelp }
        }
        .listRowBackground(MobileTheme.surface)
        Section(NSLocalizedString("画面偏好", comment: "")) {
            Picker(NSLocalizedString("偏好模式", comment: ""), selection: profile.videoPreference) {
                ForEach(VideoAdaptationPolicy.allCases) { policy in
                    Text(policy.title).tag(policy)
                }
            }
            let recommended = session.recommendedVideoQuality
            let labels = qualityTitles.enumerated().map { index, title in
                index == recommended ? String(format: NSLocalizedString("%1$@（推荐）", comment: ""), title) : title
            }
            Picker(NSLocalizedString("画面质量", comment: ""), selection: Binding(
                get: { RemoteVideoSettings.quality(saved: profile.wrappedValue.savedVideoQuality, recommended: recommended) },
                set: { profile.wrappedValue.savedVideoQuality = $0 }
            )) {
                ForEach(labels.indices, id: \.self) { index in
                    Text(labels[index]).tag(index)
                }
            }
            VStack(alignment: .leading, spacing: 6) {
                Text(NSLocalizedString("画面采集帧率", comment: "")).font(.subheadline)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(RemoteVideoSettings.frameRates, id: \.self) { rate in
                            let selected = profile.wrappedValue.savedVideoRate == rate
                            Button {
                                profile.wrappedValue.savedVideoRate = rate
                            } label: {
                                Text("\(rate)")
                                    .font(.caption.weight(selected ? .semibold : .regular))
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 6)
                                    .background(selected ? MobileTheme.accent : MobileTheme.badge,
                                                in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                                    .foregroundStyle(selected ? Color.white : MobileTheme.ink)
                            }
                            .buttonStyle(PressScaleButtonStyle())
                        }
                    }
                }
            }
            VStack(alignment: .leading, spacing: 6) {
                Text(NSLocalizedString("默认最大码率", comment: "")).font(.subheadline)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(RemoteVideoSettings.maxBitrates, id: \.self) { bps in
                            let selected = profile.wrappedValue.savedVideoMaxBitrateBps == bps
                            Button {
                                profile.wrappedValue.savedVideoMaxBitrateBps = bps
                            } label: {
                                Text(RemoteVideoSettings.bitrateLabel(bps))
                                    .font(.caption.weight(selected ? .semibold : .regular))
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 6)
                                    .background(selected ? MobileTheme.accent : MobileTheme.badge,
                                                in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                                    .foregroundStyle(selected ? Color.white : MobileTheme.ink)
                            }
                            .buttonStyle(PressScaleButtonStyle())
                        }
                    }
                }
            }
        }
        .listRowBackground(MobileTheme.surface)
        Section(NSLocalizedString("屏幕方向", comment: "")) {
            settingsToggle(NSLocalizedString("自动旋转屏幕", comment: ""), isOn: profile.autoRotate,
                           help: NSLocalizedString("手机全屏会话中，开启后画面随手机旋转，不受系统方向锁定影响。关闭后锁定当前方向。", comment: ""))
        }
        .listRowBackground(MobileTheme.surface)
    }

    @ViewBuilder private var applicationSettings: some View {
        if UIDevice.current.userInterfaceIdiom == .pad {
            PencilShortcutSettings()
        }
        Section {
            Toggle(NSLocalizedString("切换应用时进入画中画", comment: ""), isOn: $pictureInPicture.automaticStartEnabled)
        }
        .listRowBackground(MobileTheme.surface)
        Section {
            Toggle(NSLocalizedString("强制中继连接", comment: ""), isOn: $session.forceRelay)
                .disabled(session.isConnecting || session.isConnected)
            DisclosureGroup(isExpanded: $serverConfigurationExpanded) {
                Toggle(NSLocalizedString("使用自定义服务器", comment: ""), isOn: $usesCustomServer)
                if usesCustomServer {
                    LabeledContent(NSLocalizedString("地址", comment: "")) {
                        TextField(NSLocalizedString("填写服务器地址", comment: ""), text: $customServerHost)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .keyboardType(.URL)
                            .multilineTextAlignment(.trailing)
                            .focused($focusedServerField, equals: .host)
                            .submitLabel(.next)
                            .onSubmit { focusedServerField = .port }
                            .accessibilityLabel(NSLocalizedString("服务器地址", comment: ""))
                    }
                    LabeledContent(NSLocalizedString("端口", comment: "")) {
                        TextField(NSLocalizedString("填写端口", comment: ""), text: $customServerPort)
                            .keyboardType(.numberPad)
                            .multilineTextAlignment(.trailing)
                            .focused($focusedServerField, equals: .port)
                            .accessibilityLabel(NSLocalizedString("服务器端口", comment: ""))
                    }
                }
                VStack(alignment: .leading, spacing: 6) {
                    Toggle(NSLocalizedString("远控数据也使用代理", comment: ""), isOn: $proxyRemoteSession)
                    Text(NSLocalizedString("网络代理", comment: ""))
                    TextField(NSLocalizedString("proxy:8080（留空直连）", comment: ""), text: $proxyAddress)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .focused($focusedServerField, equals: .proxy)
                        .submitLabel(.done)
                        .onSubmit { focusedServerField = nil }
                        .accessibilityLabel(NSLocalizedString("HTTP 代理", comment: ""))
                }
            } label: {
                HStack {
                    Text(NSLocalizedString("服务器", comment: ""))
                    Spacer()
                    Text(usesCustomServer ? NSLocalizedString("自定义", comment: "") : NSLocalizedString("默认", comment: ""))
                        .foregroundStyle(MobileTheme.secondary)
                }
            }
        } footer: {
            if let serverConfigurationError {
                Text(serverConfigurationError)
                    .foregroundStyle(MobileTheme.error)
            }
            if let warning = session.identityStorageWarning {
                Text(warning)
                    .foregroundStyle(MobileTheme.warning)
            }
            VStack(spacing: 4) {
                Text(!session.hasNetworkConsent ? NSLocalizedString("完成隐私授权后登记本机身份", comment: "") : session.localIdentity.isEmpty
                     ? NSLocalizedString("正在获取本机 ID…", comment: "")
                     : String(format: NSLocalizedString("本机 ID  %1$@", comment: ""), String(describing: session.localIdentity)))
                    .monospacedDigit()
                    .textSelection(.enabled)
                Text(NSLocalizedString("本设备仅作为控制端使用，无访问密码", comment: ""))
            }
            .font(.caption2)
            .foregroundStyle(MobileTheme.secondary)
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
            .padding(.top, 16)
        }
        .listRowBackground(MobileTheme.surface)
        PrivacySettingsSection(session: session)
        Section {
            NavigationLink(NSLocalizedString("本机配对信息", comment: "")) {
                DevicePairingView(deviceID: session.localIdentity)
            }
        }
        .listRowBackground(MobileTheme.surface)
        Section {
            NavigationLink {
                ThirdPartyLicensesView(session: session)
            } label: {
                HStack {
                    Text(NSLocalizedString("关于", comment: ""))
                    Spacer()
                    if appUpdates.updateAvailable {
                        Text(NSLocalizedString("新版本", comment: "")).foregroundStyle(MobileTheme.secondary)
                        UpdateDot()
                    }
                }
            }
            .accessibilityLabel(appUpdates.updateAvailable ? NSLocalizedString("关于，有新版本", comment: "") : NSLocalizedString("关于", comment: ""))
        }
        .listRowBackground(MobileTheme.surface)
    }

    var body: some View {
        Form {
            Section(NSLocalizedString("主题模式", comment: "")) {
                Picker(NSLocalizedString("主题模式", comment: ""), selection: $themeMode) {
                    ForEach(ThemeMode.allCases, id: \.self) { mode in
                        Text(mode.title).tag(mode)
                    }
                }
                .pickerStyle(.segmented)
                .labelsHidden()
            }
            .listRowBackground(MobileTheme.surface)
            if !session.recentConnections.isEmpty {
                Section {
                    Picker(NSLocalizedString("会话设置", comment: ""), selection: $profileDeviceID) {
                        Text(NSLocalizedString("全局默认设置", comment: "")).tag("")
                        ForEach(session.recentConnections) { device in
                            Text(device.displayName == device.id ? device.id : "\(device.displayName) · \(device.id)")
                                .tag(device.id)
                        }
                    }
                    if let key = profileKey {
                        Toggle(NSLocalizedString("使用设备专属设置", comment: ""), isOn: Binding(
                            get: { session.devicePreferences(for: key) != nil },
                            set: { enabled in
                                if enabled { session.savePreferences(.global, for: key) }
                                else { session.removeDevicePreferences(for: key) }
                            }))
                    }
                }
                .listRowBackground(MobileTheme.surface)
            }
            if profileKey == nil || session.devicePreferences(for: profileKey) != nil { sessionSettings }
            if profileKey == nil { applicationSettings }
        }
        .alert(NSLocalizedString("设置", comment: ""), isPresented: Binding(
            get: { toggleHelp != nil }, set: { if !$0 { toggleHelp = nil } })) {
            Button(NSLocalizedString("知道了", comment: "")) { toggleHelp = nil }
        } message: { Text(toggleHelp ?? "") }
        .readableContentWidth()
        .mobileListBackground()
        .navigationTitle(NSLocalizedString("设置", comment: ""))
        .navigationBarTitleDisplayMode(.inline)
        .scrollDismissesKeyboard(.interactively)
        .background {
            KeyboardDismissTapView {
                focusedServerField = nil
            }
            .allowsHitTesting(false)
        }
        .onValueChange(of: serverConfigurationExpanded) { expanded in
            if !expanded {
                focusedServerField = nil
                validateAndApplyServerConfiguration()
            }
        }
        .onValueChange(of: usesCustomServer) { isCustom in
            if !isCustom { useDefaultServer() }
        }
        .onValueChange(of: focusedServerField) { field in
            if field == nil { validateAndApplyServerConfiguration() }
        }
        .onDisappear {
            // Native back navigation can remove the view before focus updates.
            focusedServerField = nil
            validateAndApplyServerConfiguration()
        }
        .toolbar {
            ToolbarItemGroup(placement: .keyboard) {
                Spacer()
                Button(NSLocalizedString("完成", comment: "")) {
                    focusedServerField = nil
                }
            }
        }
    }

    private func useDefaultServer() {
        serverConfigurationError = nil
        focusedServerField = nil
        customServerHost = ""
        customServerPort = ""
        validateAndApplyServerConfiguration()
    }

    private func validateAndApplyServerConfiguration() {
        guard let proxy = CrossDeskRTCBridge.normalizedProxy(proxyAddress, full: proxyRemoteSession) else {
            serverConfigurationError = NSLocalizedString("请检查代理地址和账号设置。", comment: "")
            return
        }
        guard usesCustomServer else {
            serverConfigurationError = nil
            session.setNetworkSettings(server: nil, proxy: proxy, full: proxyRemoteSession)
            return
        }
        let host = customServerHost.trimmingCharacters(in: .whitespacesAndNewlines)
        let port = customServerPort.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !host.isEmpty else {
            serverConfigurationError = NSLocalizedString("请输入服务器地址，或关闭“使用自定义服务器”。", comment: "")
            return
        }
        guard let portNumber = Int(port), (1...65535).contains(portNumber) else {
            serverConfigurationError = NSLocalizedString("请输入 1–65535 范围内的端口，或关闭“使用自定义服务器”。", comment: "")
            return
        }
        serverConfigurationError = nil
        customServerHost = host
        customServerPort = String(portNumber)
        session.setNetworkSettings(server: SignalServerConfiguration(host: host, signalPort: portNumber), proxy: proxy, full: proxyRemoteSession)
    }
}
