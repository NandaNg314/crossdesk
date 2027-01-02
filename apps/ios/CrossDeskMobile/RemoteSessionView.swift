import SwiftUI
import GameController
import UIKit
import UniformTypeIdentifiers

private enum RemoteKeyboardMetrics {
    static let keySpacing: CGFloat = 5
    static let rowSpacing: CGFloat = 6
    static let cornerRadius: CGFloat = 7
    static let panelPadding: CGFloat = 6
    static let tabHeight: CGFloat = 36

    // Allow 44 points per key in the 16-unit PC layout and room for
    // Esc and F1–F12 between the two ends of the toolbar.
    static let fullKeyboardWidth: CGFloat = 820

    static func minimumPadHeight(width: CGFloat, bottomInset: CGFloat) -> CGFloat {
        // Leave room for both legends on a number key. The paged layout
        // also needs tabs and a second row of function keys.
        let full = width >= fullKeyboardWidth
        let rows: CGFloat = full ? 5 : 6
        let keybed = rows * 40 + (rows - 1) * rowSpacing + 2 * panelPadding
        return RemoteKeyboardInputBar.barHeight + (full ? 0 : tabHeight) + keybed + bottomInset
    }
}

private enum RemoteKeyboardMode: String {
    case system
    case computer
    case shortcuts
}

enum FloatingMenuPage: Hashable {
    case controls, videoSettings, networkStats, clipboard, files, browser
}

private extension EnvironmentValues {
    var hasVerticalSystemBar: Bool {
        // The vertical bar environment value ships with the iOS 27.1 SDK.
        #if canImport(SwiftUI, _version: 8.0.85)
        if #available(iOS 27.1, *) { return toolbarVerticalEdge != nil }
        #endif
        return false
    }
}

private struct SessionWindowReader: UIViewRepresentable {
    @Binding var fillsDisplay: Bool

    final class ReaderView: UIView {
        var report: ((Bool) -> Void)?
        private var lastValue: Bool?

        override func didMoveToWindow() {
            super.didMoveToWindow()
            setNeedsLayout()
        }

        override func layoutSubviews() {
            super.layoutSubviews()
            guard let window, let screen = window.windowScene?.screen else { return }
            // A large multitasking window can also have regular width. Compare
            // all four edges on the window's own display, allowing half a pixel.
            let display = screen.fixedCoordinateSpace
            let frame = window.convert(window.bounds, to: display)
            let bounds = display.bounds
            let tolerance = 0.5 / screen.scale
            let fillsDisplay = !frame.isEmpty &&
                abs(frame.minX - bounds.minX) <= tolerance &&
                abs(frame.minY - bounds.minY) <= tolerance &&
                abs(frame.maxX - bounds.maxX) <= tolerance &&
                abs(frame.maxY - bounds.maxY) <= tolerance
            guard fillsDisplay != lastValue else { return }
            lastValue = fillsDisplay
            // Publish only the latest result after SwiftUI finishes layout.
            DispatchQueue.main.async { [weak self] in
                guard let self, self.lastValue == fillsDisplay else { return }
                self.report?(fillsDisplay)
            }
        }
    }

    func makeUIView(context: Context) -> ReaderView {
        let view = ReaderView()
        view.isUserInteractionEnabled = false
        return view
    }

    func updateUIView(_ view: ReaderView, context: Context) {
        view.report = { fillsDisplay = $0 }
    }
}

private struct WindowsUnlockSheet: View {
    @ObservedObject var session: RemoteSessionModel
    @State private var password = ""
    @State private var blank: Bool
    @State private var remember: Bool
    @State private var useDraft: Bool

    init(session: RemoteSessionModel) {
        self.session = session
        _blank = State(initialValue: session.hasBlankWindowsDraft)
        _remember = State(initialValue: session.hasWindowsDraft)
        _useDraft = State(initialValue: session.hasWindowsDraft && !session.hasBlankWindowsDraft)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if session.hasWindowsDraft && !session.hasBlankWindowsDraft {
                        Toggle("确认使用已填写的密码解锁此 Windows 账号", isOn: $useDraft)
                            .onValueChange(of: useDraft) { if $0 { blank = false; password = "" } }
                    }
                    if !useDraft {
                        SecureField("Windows 账号密码", text: $password)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                            .disabled(blank)
                        if session.windowsAllowsBlank {
                            Toggle("此账号未设置密码", isOn: $blank)
                                .onValueChange(of: blank) { if $0 { password = "" } }
                        }
                    }
                    Toggle("下次直接登录", isOn: $remember)
                } footer: {
                    Text("保存在本机，供解锁此设备上的账号时使用。")
                }
                .listRowBackground(MobileTheme.surface)
                Section {
                    Button("解锁") {
                        session.submitWindowsUnlock(password: password, blank: blank, remember: remember, useDraft: useDraft)
                    }.disabled(!useDraft && !blank && (password.isEmpty || password.utf8.count > 1024 || password.contains("\0")))
                    Button("在 Windows 登录界面使用 PIN") { session.cancelWindowsUnlock() }
                }
                .listRowBackground(MobileTheme.surface)
            }
            .mobileListBackground()
            .navigationTitle("远端 Windows 已锁屏")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { session.cancelWindowsUnlock() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .onDisappear { password = "" }
    }
}

struct RemoteSessionView: View {
    private struct FileSelection: Identifiable {
        let generation: UUID
        var id: UUID { generation }
    }

    @ObservedObject var session: RemoteSessionModel
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.layoutDirection) private var layoutDirection
    @Environment(\.hasVerticalSystemBar) private var hasVerticalSystemBar
    @StateObject private var mouseInput = RemoteMouseInput()
    @State private var draggedMouseBarCenter: CGPoint?
    @State private var draggedCollapsedMouseCenter: CGPoint?
    @State private var gameActive = false
    @State private var showViewOnlyNotice = false
    @State private var hudToastMessage: String?
    @State private var hudToastTask: Task<Void, Never>?
    @State private var editingGameControls = false
    @State private var surfaceFrame = CGRect.zero
    @State private var controlsFrame = CGRect.zero
    @State private var iPadWindowFillsDisplay = false
    @StateObject private var systemKeyboardContext = RemoteKeyboardInputContext()
    @StateObject private var keyboardGeometry = RemoteKeyboardGeometry()
    @StateObject private var shortcutStore = RemoteShortcutStore()
    @State private var shortcutManagerVisible = false
    @State private var shortcutManagerPlatform = "unknown"
    @State private var previousKeyboardMode: RemoteKeyboardMode = .computer
    @State private var keyboardInputVisible = false
    @State private var keyboardViewport: KeyboardViewport = .keepViewport
    @State private var keyboardMode: RemoteKeyboardMode = .system
    @State private var animateSystemKeyboardPresentation = true
    @State private var waitingForSystemKeyboard = false
    @State private var viewport = RemoteViewportState()
    @State private var videoBottom: CGFloat?
    @State private var privacyControlFrames: [CGRect] = []
    @State private var fileSelection: FileSelection?
    @State private var disconnectConfirmationVisible = false
    @State private var cursorPosition: CGPoint?
    @State private var statusMenuVisible = false
    @State private var menuPage: FloatingMenuPage = .controls
    @State private var floatingEditorVisible = false
    private static let orbDiameter: CGFloat = 54
    @State private var statusOrbIdle = false
    @State private var statusOrbHovered = false
    @GestureState private var statusOrbPressed = false
    @State private var statusOrbDragTranslation: CGSize?

    private var sessionStatusBackground: some View {
        RoundedRectangle(cornerRadius: 14).fill(.black.opacity(0.55))
    }

    var body: some View {
        let idiom = UIDevice.current.userInterfaceIdiom
        let hideSystemOverlays = idiom == .phone || iPadWindowFillsDisplay
        let videoEdges: Edge.Set = iPadWindowFillsDisplay || hasVerticalSystemBar ? .all : (idiom == .phone ? .bottom : [])
        let lift = keyboardLift
        let mouseLayout = virtualMouseLayout(keyboardLift: lift)
        let inputSuppressed = scenePhase != .active || gameActive || statusMenuVisible ||
            disconnectConfirmationVisible || fileSelection != nil || shortcutManagerVisible ||
            floatingEditorVisible ||
            session.privacyScreen.unlockNotice || session.windowsUnlockPrompt ||
            session.windowsUnlockNotice != nil || session.remoteUpdateMessage != nil
        ZStack {
            Color.black.ignoresSafeArea()
            GeometryReader { proxy in
                ZStack(alignment: .topLeading) {
                    if let videoRect = RemoteVideoGeometry.videoRect(
                        containerSize: proxy.size,
                        videoSize: session.displayGeometrySize,
                        fill: session.preferences.fillScreen
                    ) {
                        ZStack(alignment: .topLeading) {
                            NativeVideoView(
                                frames: session.videoFrames,
                                onFrameSubmitted: session.recordVideoFrameSubmission,
                                pictureInPicture: session.pictureInPicture
                            )

                            if ((mouseLayout == nil || !fixedMousePointer) && (!session.nativeTouchEnabled || gameActive || mouseLayout != nil)) || mouseInput.showsHardwareCursor,
                               !gameActive || !session.supportsRelativeMouse, let cursorPosition = session.viewOnly ? session.remoteCursorPosition : cursorPosition,
                               session.hasVideoFrame, session.remoteCursorShape != 1 {
                                RemoteCursorOverlay(
                                    normalizedPosition: cursorPosition,
                                    normalizedVisualOffset:
                                        session.remoteCursorVisualOffset,
                                    contentSize: videoRect.size,
                                    viewportScale: viewport.scale,
                                    bitmap: session.remoteCursorBitmap,
                                    shape: session.remoteCursorShape
                                )
                                .allowsHitTesting(false)
                            }
                        }
                            .frame(width: videoRect.width,
                                   height: videoRect.height)
                            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).maxY } action: { videoBottom = $0 }
                            .position(x: videoRect.midX, y: videoRect.midY)
                            .scaleEffect(viewport.scale, anchor: .center)
                            .offset(x: viewport.offset.width + (mouseLayout?.pan.width ?? 0),
                                    y: viewport.offset.height + (mouseLayout?.pan.height ?? 0) - lift)
                    }

                    RemoteTouchInputView(
                        mouseInput: mouseInput,
                        keyboardGeometry: keyboardInputVisible ? keyboardGeometry : nil,
                        keyboardLift: lift,
                        fittedKeyboardPanLimit: fittedKeyboardPanLimit,
                        keyboardViewportChanged: keyboardInputVisible ? { keyboardViewport = $0 } : nil,
                        hardwareInputEnabled: !session.viewOnly && session.isConnected && session.hasVideoFrame && !inputSuppressed,
                        supportsPreciseWheel: session.supportsPreciseWheel,
                        captureKeyboard: !keyboardInputVisible || keyboardMode != .system,
                        swapCtrlAndCommand: session.keyboardProfile.isEmpty && session.swapCtrlAndCommand,
                        mappedTypingKeys: session.mappedTypingKeys,
                        mappedShortcuts: session.mappedShortcuts,
                        sendKey: session.sendKeyState,
                        keyboardInputContext: systemKeyboardContext,
                        videoSize: session.displayGeometrySize,
                        fillScreen: session.preferences.fillScreen,
                        viewOnly: session.viewOnly,
                        nativeTouch: session.nativeTouchEnabled && scenePhase == .active,
                        nativePen: session.supportsNativePen,
                        pencilDoubleTap: {
                            if let shortcut = shortcutStore.pencilDoubleTap { session.sendShortcut(shortcut) }
                        },
                        sendTouch: { contacts in
                            let release = contacts.count == 1 && contacts[0].count >= 4 && contacts[0][1].intValue == 2
                            session.bridge.sendTouch(contacts: contacts, display: session.selectedDisplay,
                                                     focusRequest: session.focusRequest(release: release && !keyboardInputVisible))
                        },
                        fixedPicture: session.preferences.fixedPicture,
                        virtualMousePan: mouseLayout?.pan,
                        mouseBarFollowsPointer: mouseBarFollowsPointer,
                        fixedHotspot: mouseLayout?.fixedHotspotOnSurface,
                        controlMode: session.preferences.mouseControlMode,
                        remoteCursorPosition: session.remoteCursorPosition,
                        remoteCursorPositionRevision: session.remoteCursorPositionRevision,
                        viewport: viewport,
                        viewportChanged: { viewport = $0 },
                        move: { x, y in
                            mouseInput.position(x: x, y: y)
                            let pt = CGPoint(x: CGFloat(x), y: CGFloat(y))
                            cursorPosition = pt
                            mouseInput.virtualPointer = pt
                            session.bridge.sendPointer(x: x, y: y, action: .move, focusRequest: 0)
                        },
                        leftDown: { x, y in
                            mouseInput.position(x: x, y: y)
                            mouseInput.virtualPointer = CGPoint(x: CGFloat(x), y: CGFloat(y))
                            mouseInput.setGestureLeft(true)
                        },
                        leftUp: { x, y in
                            mouseInput.position(x: x, y: y)
                            mouseInput.virtualPointer = CGPoint(x: CGFloat(x), y: CGFloat(y))
                            mouseInput.setGestureLeft(false)
                        },
                        rightClick: { x, y in
                            mouseInput.position(x: x, y: y)
                            mouseInput.virtualPointer = CGPoint(x: CGFloat(x), y: CGFloat(y))
                            mouseInput.clickRight()
                        },
                        scroll: { x, y, delta in
                            mouseInput.position(x: x, y: y)
                            let pt = CGPoint(x: CGFloat(x), y: CGFloat(y))
                            cursorPosition = pt
                            mouseInput.virtualPointer = pt
                            session.sendScroll(x: x, y: y, delta: delta)
                        }
                    )
                    .frame(width: proxy.size.width, height: proxy.size.height)
                    .allowsHitTesting(!gameActive && session.hasVideoFrame)

                }
                .frame(width: proxy.size.width, height: proxy.size.height)
                .clipped()
                .onAppear { surfaceFrame = proxy.frame(in: .global) }
                .onValueChange(of: proxy.frame(in: .global)) { surfaceFrame = $0 }
            }
            // Remote pointer coordinates are measured from the left edge of the video.
            .environment(\.layoutDirection, .leftToRight)
            // Video and touch share the same bounds. Floating controls stay in the safe area.
            .ignoresSafeArea(.container, edges: videoEdges)
            .ignoresSafeArea(.keyboard)
            .onValueChange(of: mouseBarFollowsPointer ? mouseLayout?.pan : nil) { pan in
                guard let pan else {
                    if viewport.freelyPanned { viewport = RemoteViewportState(scale: viewport.scale) }
                    return
                }
                // Retain the edge pan so reversing direction moves the mouse immediately.
                guard abs(pan.width) > 0.001 || abs(pan.height) > 0.001 else { return }
                if keyboardInputVisible { keyboardViewport = .keepViewport }
                viewport = RemoteViewportState(scale: viewport.scale,
                    offset: CGSize(width: viewport.offset.width + pan.width,
                                   height: viewport.offset.height + pan.height - lift), freelyPanned: true)
            }
            .onValueChange(of: surfaceFrame.width > surfaceFrame.height && viewport.scale == 1) { landscapeAtFit in
                if landscapeAtFit && fixedMousePointer {
                    mouseInput.virtualPointer = nil
                    viewport = RemoteViewportState()
                }
            }
            .transaction { transaction in
                transaction.animation = nil
                transaction.disablesAnimations = true
            }

            if !session.hasVideoFrame {
                VStack(spacing: 12) {
                    ProgressView()
                        .tint(.white)
                    Text(session.videoStatus)
                        .font(.callout.monospacedDigit())
                        .foregroundStyle(.white)
                }
                .padding(20)
                .background(sessionStatusBackground)
                .allowsHitTesting(true)
            }

            if keyboardInputVisible {
                ZStack {
                    if keyboardMode == .system {
                        RemoteSystemKeyboard(session: session,
                            inputContext: systemKeyboardContext,
                            geometry: keyboardGeometry,
                            animatePresentation: animateSystemKeyboardPresentation,
                            didPresent: { waitingForSystemKeyboard = false },
                            shortcuts: shortcutStore.pinned(platform: session.remotePlatform.rawValue),
                            sendShortcut: session.sendShortcut,
                            showShortcuts: { previousKeyboardMode = .shortcuts; keyboardMode = .shortcuts },
                            pasteClipboard: pasteLocalClipboardToRemote,
                            switchKeyboard: { keyboardMode = .computer },
                            dismiss: { keyboardInputVisible = false })
                    }
                    if keyboardMode != .system || waitingForSystemKeyboard {
                        dockedKeyboard
                    }
                }
                .zIndex(20)
            }

            // 悬浮自定义按键层（多指独立触控，按键外触摸自动穿透给远程画面）
            if session.isConnected && session.hasVideoFrame {
                FloatingKeymapOverlayRepresentable(
                    store: session.floatingKeymap,
                    platform: session.remotePlatform.rawValue,
                    viewOnly: session.viewOnly,
                    suppressed: inputSuppressed || session.pictureInPicture.isRendering,
                    mouseInput: mouseInput,
                    onRawKey: { code, down in
                        session.bridge.sendVirtualKeyCode(UInt(code), isDown: down)
                    },
                    onPaste: { pasteLocalClipboardToRemote() },
                    onOpenMenu: { toggleStatusMenu() },
                    onToggleKeyboard: {
                        keyboardMode = .system
                        keyboardInputVisible.toggle()
                    },
                    onOpenClipboard: {
                        keyboardInputVisible = false
                        menuPage = .clipboard
                        withAnimation(.easeOut(duration: 0.14)) { statusMenuVisible = true }
                    }
                )
                .ignoresSafeArea(.keyboard)
                .zIndex(22)
            }

            // 全屏所见即所得悬浮按键编辑器：叠加在实时视频之上，开启时暂停普通远控触摸。
            if floatingEditorVisible {
                FloatingKeymapEditorOverlay(
                    store: session.floatingKeymap,
                    session: session,
                    platform: session.remotePlatform.rawValue,
                    onClose: { floatingEditorVisible = false }
                )
                .zIndex(40)
                .transition(.opacity)
            }

            if !floatingEditorVisible {
                floatingStatusControls(mouseLayout: mouseLayout)
                    .zIndex(30)
            }

            if session.isConnected && session.privacyScreen.unlockNotice {
                privacyUnlockOverlay.zIndex(60)
            }
            if disconnectConfirmationVisible {
                disconnectConfirmationOverlay
                    .zIndex(50)
            }
        }
        .background {
            if idiom == .pad {
                SessionWindowReader(fillsDisplay: $iPadWindowFillsDisplay)
            }
        }
        .overlay(alignment: .top) {
            VStack(spacing: 8) {
                if let toast = hudToastMessage ?? session.floatingToastMessage {
                    HudCapsule(text: toast)
                        .transition(.move(edge: .top).combined(with: .opacity))
                } else if showViewOnlyNotice && session.viewOnly {
                    HudCapsule(text: NSLocalizedString("当前处于仅观看模式", comment: ""))
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 16)
            .allowsHitTesting(false)
            .animation(.easeOut(duration: 0.18), value: hudToastMessage)
        }
        .task(id: session.isConnected) {
            showViewOnlyNotice = session.isConnected && session.viewOnly
            guard showViewOnlyNotice else { return }
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            if !Task.isCancelled { showViewOnlyNotice = false }
        }
        .onValueChange(of: session.viewOnly) { if !$0 { showViewOnlyNotice = false } }
        .onPreferenceChange(PrivacyControlFrames.self) { privacyControlFrames = $0 }
        .statusBarHidden(hideSystemOverlays || hasVerticalSystemBar)
        .persistentSystemOverlays(hideSystemOverlays ? .hidden : .automatic)
        .sheet(isPresented: Binding(
            get: { session.windowsUnlockPrompt },
            set: { if !$0 && session.windowsUnlockPrompt { session.cancelWindowsUnlock() } }
        )) { WindowsUnlockSheet(session: session) }
        .onValueChange(of: session.windowsUnlockPrompt) { visible in
            if visible {
                gameActive = false
                mouseInput.releaseAll()
                keyboardInputVisible = false
                shortcutManagerVisible = false
                floatingEditorVisible = false
            }
        }
        .alert(NSLocalizedString("解锁", comment: ""), isPresented: Binding(
            get: { session.windowsUnlockNotice != nil },
            set: { if !$0 { session.windowsUnlockNotice = nil } }
        )) {
            Button("确认", role: .cancel) { session.windowsUnlockNotice = nil }
        } message: { Text(session.windowsUnlockNotice ?? "") }
        .alert(NSLocalizedString("升级提示", comment: ""), isPresented: Binding(
            get: { !session.privacyScreen.unlockNotice && !session.windowsUnlockPrompt && session.windowsUnlockNotice == nil && session.remoteUpdateMessage != nil },
            set: { if !$0 && !session.privacyScreen.unlockNotice { session.dismissRemoteUpdate() } }
        )) {
            Button(NSLocalizedString("知道了", comment: ""), role: .cancel) { session.dismissRemoteUpdate() }
        } message: {
            Text(session.remoteUpdateMessage ?? "")
        }
        .onValueChange(of: session.privacyScreen.unlockNotice) { visible in
            if visible {
                gameActive = false
                mouseInput.releaseAll()
                keyboardInputVisible = false
                shortcutManagerVisible = false
                floatingEditorVisible = false
            }
        }
        .onAppear {
            gameActive = !session.viewOnly && session.preferences.gameMode && !session.privacyScreen.unlockNotice && !session.windowsUnlockPrompt
            mouseInput.pointerSensitivity = session.preferences.pointerSensitivity
            mouseInput.pointerAcceleration = session.preferences.pointerAcceleration
            mouseInput.send = { x, y, flag, wheel in
                cursorPosition = CGPoint(x: CGFloat(x), y: CGFloat(y))
                if flag == 1 || flag == 3 || flag == 5 { systemKeyboardContext.remoteFocusWillChange() }
                if flag != 0 { session.cancelTextFocus() }
                switch flag {
                case 0: session.bridge.sendPointer(x: x, y: y, action: .move, focusRequest: 0)
                case 1: session.bridge.sendPointer(x: x, y: y, action: .leftDown, focusRequest: 0)
                case 2: session.bridge.sendPointer(x: x, y: y, action: .leftUp, focusRequest: session.focusRequest(release: !keyboardInputVisible))
                case 3: session.bridge.sendPointer(x: x, y: y, action: .rightDown, focusRequest: 0)
                case 4: session.bridge.sendPointer(x: x, y: y, action: .rightUp, focusRequest: 0)
                case 5: session.bridge.sendPointer(x: x, y: y, action: .middleDown, focusRequest: 0)
                case 6: session.bridge.sendPointer(x: x, y: y, action: .middleUp, focusRequest: 0)
                case 7:
                    session.sendScroll(x: x, y: y, delta: RemoteScrollDelta(vertical: true, amount: wheel, precise: false))
                default: break
                }
            }
            if let point = session.remoteCursorPosition {
                mouseInput.position(x: Float(point.x), y: Float(point.y))
            }
        }
        .onDisappear {
            editingGameControls = false
            mouseInput.releaseAll()
            mouseInput.send = nil
            session.cancelTextFocus()
            mouseInput.lastPrimaryInput = nil
            keyboardInputVisible = false
            // A full-screen picker temporarily covers the session. Keep the
            // current viewport and the transfer list for the return trip.
            guard fileSelection == nil else { return }
            viewport = RemoteViewportState()
            cursorPosition = nil
            statusMenuVisible = false
            statusOrbDragTranslation = nil
            statusOrbHovered = false
            statusOrbIdle = false
        }
        .onValueChange(of: session.selectedDisplay) { _ in
            gameActive = false
            mouseInput.lastPrimaryInput = nil
            keyboardViewport = .keepViewport
            systemKeyboardContext.remoteFocusWillChange()
            mouseInput.releaseAll()
            if session.preferences.fixedMousePointer { mouseInput.virtualPointer = nil }
            mouseInput.position(x: 0.5, y: 0.5)
            cursorPosition = nil
            viewport = RemoteViewportState()
        }
        .onValueChange(of: session.nativeTouchEnabled) { _ in
            mouseInput.showsHardwareCursor = false
        }
        .onValueChange(of: fixedMousePointer) { pinned in
            mouseInput.releaseAll()
            if pinned { mouseInput.virtualPointer = nil }
            if !pinned && viewport.freelyPanned { viewport = RemoteViewportState(scale: viewport.scale) }
        }
        .onValueChange(of: gameActive) { active in
            if !active { editingGameControls = false }
            mouseInput.showsHardwareCursor = false
        }
        .onValueChange(of: session.preferences.mouseControlMode) { _ in
            mouseInput.releaseAll()
            cursorPosition = session.remoteCursorPosition
            if let point = cursorPosition {
                mouseInput.position(x: Float(point.x), y: Float(point.y))
            }
        }
        .onValueChange(of: session.preferences.pointerSensitivity) { value in
            mouseInput.pointerSensitivity = value
        }
        .onValueChange(of: session.preferences.pointerAcceleration) { value in
            mouseInput.pointerAcceleration = value
        }
        .onValueChange(of: session.preferences.fillScreen) { _ in
            mouseInput.releaseAll()
            viewport = RemoteViewportState()
            mouseInput.virtualPointer = session.preferences.fixedMousePointer ? nil : mouseInput.virtualPointer
        }
        .onValueChange(of: scenePhase) { phase in
            if phase != .active { mouseInput.releaseAll(); session.cancelTextFocus() }
            if phase == .background { keyboardInputVisible = false }
        }
        .onReceive(session.editableFieldTapped) { _ in
            guard scenePhase == .active, !gameActive, !statusMenuVisible, !shortcutManagerVisible,
                  !session.pictureInPicture.isRendering, !session.pictureInPicture.isPaused,
                  !session.privacyScreen.unlockNotice, !session.windowsUnlockPrompt,
                  !disconnectConfirmationVisible, fileSelection == nil,
                  !keyboardInputVisible, GCKeyboard.coalesced == nil else { return }
            keyboardMode = .system
            keyboardInputVisible = true
        }
        .onValueChange(of: keyboardInputVisible) { visible in
            session.cancelTextFocus()
            keyboardViewport = visible ? .followInput(mouseInput.lastPrimaryInput) : .keepViewport
            if !visible {
                animateSystemKeyboardPresentation = true
                waitingForSystemKeyboard = false
            }
        }
        .onValueChange(of: session.isConnected) { connected in
            if !connected {
                gameActive = false
                mouseInput.releaseAll()
                if session.preferences.fixedMousePointer { mouseInput.virtualPointer = nil }
                keyboardInputVisible = false
                shortcutManagerVisible = false
                floatingEditorVisible = false
            }
        }
        .onValueChange(of: session.remoteCursorPositionRevision) { _ in
            guard !mouseInput.hasVirtualButton, mouseInput.hardwareButtons == 0,
                  mouseInput.touchSurface?.fingerControlsPointer != true, let position = session.remoteCursorPosition else { return }
            mouseInput.position(x: Float(position.x), y: Float(position.y))
            cursorPosition = position
        }
        // In a sheet on iPadOS the system picker can ignore taps on Open
        // near the rounded corner. Give it the full window for hit testing.
        .fullScreenCover(item: $fileSelection) { selection in
            TransferDocumentPicker(mode: .open) { urls in
                session.sendFiles(urls, generation: selection.generation)
            }
        }
        .fullScreenCover(isPresented: $shortcutManagerVisible, onDismiss: {
            if session.isConnected && scenePhase == .active && !session.privacyScreen.unlockNotice {
                keyboardMode = .shortcuts
                keyboardInputVisible = true
            }
        }) {
            RemoteShortcutManager(store: shortcutStore, platform: shortcutManagerPlatform)
        }
    }

    private var privacyUnlockOverlay: some View {
        ZStack {
            Color.black.opacity(0.36).ignoresSafeArea().contentShape(Rectangle()).onTapGesture { }
            VStack(spacing: 0) {
                VStack(spacing: 12) {
                    Text(NSLocalizedString("隐私屏已被解锁", comment: "")).font(.headline)
                        .foregroundStyle(FloatingGlass.textPrimary)
                    Text(NSLocalizedString("被控端已通过组合键解除隐私屏。点击“锁定”将重新开启隐私屏，并禁止本机使用组合键解锁。", comment: ""))
                        .font(.subheadline).foregroundStyle(FloatingGlass.textSecondary)
                    let feedback = session.privacyScreen.feedback(at: session.privacyClock)
                    if !feedback.isEmpty {
                        Text(feedback).font(.caption).foregroundStyle(FloatingGlass.textSecondary)
                    }
                }.padding(24)
                FloatingGlassDivider()
                HStack(spacing: 0) {
                    Button(NSLocalizedString("确认", comment: "")) { session.privacyScreen.unlockNotice = false }
                        .buttonStyle(.plain)
                        .foregroundStyle(FloatingGlass.accent)
                        .frame(maxWidth: .infinity, minHeight: 48)
                    Rectangle().fill(FloatingGlass.hairline).frame(width: 0.5, height: 48)
                    Button(NSLocalizedString("锁定", comment: "")) { session.lockPrivacyScreen() }
                        .buttonStyle(.plain)
                        .fontWeight(.semibold)
                        .foregroundStyle(FloatingGlass.accent)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .disabled(session.viewOnly || !session.privacyScreen.canLock(at: session.privacyClock))
                }
            }
            .background(FloatingGlass.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .strokeBorder(FloatingGlass.hairline, lineWidth: 1)
            }
            .shadow(color: .black.opacity(0.35), radius: 18, y: 7)
            .frame(maxWidth: 380).padding(20)
        }
        .environment(\.colorScheme, .dark)
        .accessibilityAddTraits(.isModal)
    }

    private var disconnectMessage: LocalizedStringKey {
        if session.disconnectLockRequest != 0 { return "正在请求锁屏…" }
        if session.disconnectLockFailed { return "锁屏未成功，请手动锁屏后再断开连接。" }
        if session.lockOnDisconnect == true { return "所有控制端断开后锁屏" }
        if session.lockOnDisconnect == false && !session.viewOnly && session.otherControllersConnected {
            return "其他控制端正在使用此设备"
        }
        return "断开后将返回首页"
    }

    private func disconnectRow(_ label: LocalizedStringKey, color: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(label).font(.body.weight(.medium))
                .foregroundStyle(color)
                .frame(maxWidth: .infinity, minHeight: 48)
                .padding(.horizontal, 16)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private var disconnectOptions: some View {
        VStack(spacing: 0) {
            VStack(spacing: 6) {
                Text("断开远程连接？").font(.headline)
                    .foregroundStyle(FloatingGlass.textPrimary)
                Text(disconnectMessage).font(.subheadline)
                    .foregroundStyle(FloatingGlass.textSecondary)
            }
            .multilineTextAlignment(.center)
            .padding(18)
            FloatingGlassDivider()
            disconnectRow("断开连接", color: FloatingGlass.error) {
                disconnectConfirmationVisible = false
                session.disconnect()
            }
            if session.lockOnDisconnect == false && !session.viewOnly {
                FloatingGlassDivider()
                disconnectRow("锁屏并断开", color: FloatingGlass.accent) { session.requestDisconnectLock() }
                    .disabled(session.otherControllersConnected)
                    .opacity(session.otherControllersConnected ? 0.42 : 1)
            }
            FloatingGlassDivider()
            disconnectRow("取消", color: FloatingGlass.accent) { disconnectConfirmationVisible = false }
        }
        .disabled(session.disconnectLockRequest != 0)
        .opacity(session.disconnectLockRequest != 0 ? 0.55 : 1)
    }

    private var disconnectConfirmationOverlay: some View {
        GeometryReader { proxy in
            ZStack {
                Color.black.opacity(0.36).ignoresSafeArea()
                    .onTapGesture {
                        if session.disconnectLockRequest == 0 { disconnectConfirmationVisible = false }
                    }
                ViewThatFits(in: .vertical) {
                    disconnectOptions.fixedSize(horizontal: false, vertical: true)
                    ScrollView { disconnectOptions }
                        .clipped()
                        .scrollBounceBasedOnSizeIfAvailable()
                }
                .frame(width: min(320, proxy.size.width - 32))
                .background(FloatingGlass.surface,
                            in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .strokeBorder(FloatingGlass.hairline, lineWidth: 1)
                }
                .shadow(color: .black.opacity(0.35), radius: 18, y: 7)
                .padding(.vertical, 8)
                .accessibilityAddTraits(.isModal)
            }
            .frame(width: proxy.size.width, height: proxy.size.height)
        }
        .environment(\.colorScheme, .dark)
    }

    private func floatingStatusControls(mouseLayout: VirtualMouseLayout?) -> some View {
        // Keep the orb and expanded menu inside the safe area so their initial
        // positions and drag bounds clear the Dynamic Island in either orientation.
        GeometryReader { proxy in
            let containerSize = proxy.size
            let radius = Self.orbDiameter / 2
            let placement = session.preferences.statusOrbPlacement
            let dockedLeading = placement?.dockedLeading ?? false
            let restingOrbCenter = constrainedOrbCenter(
                CGPoint(x: dockedLeading ? radius : containerSize.width - radius,
                        y: placement?.centerY(in: containerSize.height) ?? 44),
                in: containerSize
            )
            let orbCenter = constrainedOrbCenter(restingOrbCenter, in: containerSize,
                                                 translation: statusOrbDragTranslation ?? .zero)
            let panelWidth = max(1, min(containerSize.width - 16, 380))

            ZStack(alignment: .topLeading) {
                if gameActive && !statusMenuVisible && !disconnectConfirmationVisible && fileSelection == nil
                    && session.remoteUpdateMessage == nil && scenePhase == .active && session.hasVideoFrame {
                    GamePadView(bridge: session.bridge, mouse: mouseInput,
                                supportsRelativeMouse: session.supportsRelativeMouse, supportsNativeTouch: session.supportsNativeTouch,
                                nativeTouch: session.nativeTouchEnabled, editing: $editingGameControls)
                        .environment(\.layoutDirection, .leftToRight)
                }
                if session.isConnected && !session.visiblePrivacyWarning.isEmpty {
                    privacyBanner(in: proxy, orb: orbCenter)
                }
                if statusMenuVisible {
                    Color.clear
                        .contentShape(Rectangle())
                        .onTapGesture {
                            withAnimation(.easeOut(duration: 0.14)) {
                                statusMenuVisible = false
                            }
                        }
                }
                if !statusMenuVisible && !editingGameControls, let mouseLayout {
                    VirtualMouseBar(input: mouseInput,
                        shape: mouseInput.showsHardwareCursor ? 1 : session.remoteCursorShape,
                        bitmap: session.remoteCursorBitmap,
                        layout: mouseLayout,
                        dragGrip: dragMouseGrip,
                        finishGripDrag: finishMouseGripDrag,
                        expanded: session.preferences.virtualMouseExpanded,
                        isCompact: mouseLayout.isCompact,
                        onSetExpanded: { next in
                            session.editSessionPreferences { $0.virtualMouseExpanded = next }
                            if !next {
                                showHudToast(NSLocalizedString("已收起虚拟鼠标，点击图标展开", comment: ""))
                            }
                        })
                        .onAppear {
                            mouseInput.setVirtualPointerBounds(mouseLayout.targetBounds, initial: mouseLayout.target)
                        }
                        .onValueChange(of: mouseLayout.targetBounds) { bounds in
                            mouseInput.setVirtualPointerBounds(bounds, initial: mouseLayout.target)
                        }
                        .onDisappear {
                            draggedMouseBarCenter = nil
                            draggedCollapsedMouseCenter = nil
                        }
                }

                FloatingMenuLayout(orbCenter: orbCenter, panelWidth: panelWidth) {
                    if statusMenuVisible {
                        FloatingSessionMenu(
                            session: session,
                            floatingStore: session.floatingKeymap,
                            page: $menuPage,
                            gameActive: gameActive,
                            toggleViewOnly: {
                                mouseInput.releaseAll()
                                keyboardInputVisible = false
                                session.viewOnly.toggle()
                                if session.viewOnly { statusMenuVisible = false }
                                gameActive = !session.viewOnly && session.preferences.gameMode
                            },
                            toggleGame: {
                                mouseInput.releaseAll()
                                keyboardInputVisible = false
                                gameActive.toggle()
                                session.editSessionPreferences { $0.gameMode = gameActive }
                                statusMenuVisible = false
                            },
                            editGameControls: {
                                editingGameControls = true
                                statusMenuVisible = false
                            },
                            toggleMouse: {
                                mouseInput.releaseAll()
                                session.editSessionPreferences {
                                    if gameActive {
                                        $0.gameMouseVisible.toggle()
                                        if $0.gameMouseVisible { $0.virtualMouseExpanded = true }
                                    } else {
                                        $0.virtualMouseVisible.toggle()
                                        if $0.virtualMouseVisible { $0.virtualMouseExpanded = true }
                                    }
                                }
                                statusMenuVisible = false
                            },
                            releaseMouse: mouseInput.releaseAll,
                            pasteClipboard: pasteLocalClipboardToRemote,
                            showKeyboard: {
                                statusMenuVisible = false
                                if !keyboardInputVisible { keyboardMode = .system }
                                keyboardInputVisible.toggle()
                            },
                            showShortcuts: {
                                statusMenuVisible = false
                                if !keyboardInputVisible { keyboardInputVisible = true }
                                keyboardMode = .shortcuts
                            },
                            chooseFile: {
                                keyboardInputVisible = false
                                fileSelection = FileSelection(generation: session.transfers.generation)
                            },
                            editFloatingKeymap: {
                                statusMenuVisible = false
                                keyboardInputVisible = false
                                floatingEditorVisible = true
                            },
                            close: {
                                withAnimation(.easeOut(duration: 0.14)) {
                                    statusMenuVisible = false
                                }
                            },
                            disconnect: {
                                mouseInput.releaseAll()
                                statusMenuVisible = false
                                keyboardInputVisible = false
                                withAnimation(.easeOut(duration: 0.18)) {
                                    session.disconnectLockFailed = false
                                    disconnectConfirmationVisible = true
                                }
                            }
                        )
                        .transition(.scale(scale: 0.94, anchor: .topTrailing)
                            .combined(with: .opacity))
                    }
                }
                .frame(width: containerSize.width, height: containerSize.height)
                .allowsHitTesting(statusMenuVisible)

                CrossDeskStatusOrb(
                    isExpanded: statusMenuVisible,
                    connected: session.isConnected,
                    privacyActive: session.privacyScreen.enabled(at: session.privacyClock)
                )
                    .frame(width: Self.orbDiameter, height: Self.orbDiameter)
                    .opacity(statusMenuVisible ? 0 : (statusOrbIdle ? 0.5 : 1))
                    .offset(x: statusOrbIdle ? (dockedLeading ? -radius : radius) : 0)
                    .animation(.easeOut(duration: 0.16), value: statusOrbIdle)
                    // Only the artwork retracts. Keep the touch target still as it wakes.
                    .contentShape(Rectangle())
                    .onHover { statusOrbHovered = $0 }
                    .gesture(orbGesture(from: restingOrbCenter, in: containerSize))
                    .onValueChange(of: statusOrbPressed) { pressed in
                        // A cancelled touch resets GestureState without calling onEnded.
                        if !pressed { statusOrbDragTranslation = nil }
                    }
                    .accessibilityAddTraits(.isButton)
                    .accessibilityAction { toggleStatusMenu() }
                    .position(orbCenter)
                    .frame(width: containerSize.width, height: containerSize.height)
                    .allowsHitTesting(!statusMenuVisible)
                    .accessibilityHidden(statusMenuVisible)
                    .clipped()
            }
            .frame(width: containerSize.width, height: containerSize.height)
            .onAppear {
                let frame = proxy.frame(in: .global)
                controlsFrame = frame
                migrateLegacyMouseCentersIfNeeded(in: frame.size)
            }
            .onValueChange(of: proxy.frame(in: .global)) { frame in
                controlsFrame = frame
                migrateLegacyMouseCentersIfNeeded(in: frame.size)
            }
            .onValueChange(of: containerSize) { _ in mouseInput.releaseAll() }
        }
        .task(id: orbCanIdle) {
            statusOrbIdle = false
            guard orbCanIdle else { return }
            do { try await Task.sleep(nanoseconds: 3_000_000_000) } catch { return }
            if !Task.isCancelled { statusOrbIdle = true }
        }
    }

    private var orbCanIdle: Bool {
        scenePhase == .active && !statusMenuVisible && !statusOrbHovered && !statusOrbPressed
    }

    private func toggleStatusMenu() {
        mouseInput.releaseAll()
        if !statusMenuVisible {
            keyboardInputVisible = false
            menuPage = .controls
        }
        withAnimation(.spring(response: 0.24, dampingFraction: 0.84)) { statusMenuVisible.toggle() }
    }

    private func orbGesture(from center: CGPoint, in size: CGSize) -> some Gesture {
        DragGesture(minimumDistance: 0, coordinateSpace: .global)
            .updating($statusOrbPressed) { _, pressed, _ in pressed = true }
            .onChanged { value in
                if statusOrbDragTranslation == nil {
                    guard isOrbDrag(value.translation) else { return }
                    mouseInput.releaseAll()
                    statusMenuVisible = false
                }
                statusOrbDragTranslation = value.translation
            }
            .onEnded { value in
                guard statusOrbDragTranslation != nil || isOrbDrag(value.translation) else {
                    toggleStatusMenu()
                    return
                }
                statusOrbDragTranslation = nil
                statusMenuVisible = false
                let end = constrainedOrbCenter(center, in: size, translation: value.translation)
                session.editSessionPreferences {
                    $0.statusOrbPlacement = .init(dockedLeading: end.x < size.width / 2, y: end.y, height: size.height)
                }
            }
    }

    private func isOrbDrag(_ translation: CGSize) -> Bool {
        hypot(translation.width, translation.height) >= 10
    }

    private var viewportVideoRect: CGRect? {
        RemoteVideoGeometry.transformedRect(containerSize: surfaceFrame.size,
            videoSize: session.displayGeometrySize, scale: viewport.scale, offset: viewport.offset,
            fill: session.preferences.fillScreen)
    }

    private var fittedKeyboardPanLimit: CGFloat {
        guard keyboardInputVisible, viewport.scale == 1, let rect = viewportVideoRect else { return 0 }
        return RemoteVideoGeometry.fittedKeyboardPanLimit(video: rect, coveredFrames: keyboardGeometry.coveredFrames)
    }

    private var keyboardLift: CGFloat {
        guard keyboardInputVisible else { return 0 }
        switch keyboardViewport {
        case .keepViewport: return 0
        case .holdLift(let lift): return lift
        case .panAtFit(let hiddenVideoFraction):
            guard let rect = viewportVideoRect else { return 0 }
            return max(0, fittedKeyboardPanLimit - hiddenVideoFraction * rect.height)
        case .followInput(let anchor):
            // Native touch sends all finger gestures to the host, including three-finger pans.
            guard !session.preferences.fixedPicture || (session.nativeTouchEnabled && keyboardMode == .system),
                  !keyboardGeometry.coveredFrames.isEmpty, let rect = viewportVideoRect else { return 0 }
            // A host app may already have focus before the first tap. At fit scale its
            // bottom row is reachable without jumping to a different part of a zoomed desktop.
            guard anchor != nil || viewport.scale == 1 else { return 0 }
            return RemoteVideoGeometry.keyboardLift(anchor: anchor ?? CGPoint(x: 0.5, y: 1), video: rect,
                surfaceSize: surfaceFrame.size, coveredFrames: keyboardGeometry.coveredFrames,
                atFit: viewport.scale == 1)
        }
    }

    private var fixedMousePointer: Bool { !gameActive && session.preferences.fixedMousePointer }
    private var mouseBarFollowsPointer: Bool { gameActive || session.preferences.mouseBarFollowsPointer }

    private func dragMouseGrip(by delta: CGSize) {
        if !session.preferences.virtualMouseExpanded {
            guard let center = virtualMouseLayout(keyboardLift: keyboardLift)?.center else { return }
            draggedCollapsedMouseCenter = CGPoint(x: center.x + delta.width, y: center.y + delta.height)
            return
        }
        if mouseBarFollowsPointer {
            mouseInput.moveVirtualPointer(by: delta, ballistic: false)
            return
        }
        guard !fixedMousePointer, let center = virtualMouseLayout(keyboardLift: keyboardLift)?.center else { return }
        draggedMouseBarCenter = CGPoint(x: center.x + delta.width, y: center.y + delta.height)
    }

    private func migrateLegacyMouseCentersIfNeeded(in size: CGSize) {
        guard size.width > 0, size.height > 0 else { return }
        let manual = session.preferences.manualMouseBarCenter
        let collapsed = session.preferences.collapsedMouseCenter
        let needsManual = manual.map { $0.x > 1 || $0.y > 1 } ?? false
        let needsCollapsed = collapsed.map { $0.x > 1 || $0.y > 1 } ?? false
        guard needsManual || needsCollapsed else { return }
        session.editSessionPreferences { _ = $0.migrateLegacyMouseCenters(in: size) }
    }

    private func finishMouseGripDrag(completed: Bool) {
        if draggedCollapsedMouseCenter != nil {
            defer { draggedCollapsedMouseCenter = nil }
            guard completed, !session.preferences.virtualMouseExpanded,
                  let center = virtualMouseLayout(keyboardLift: keyboardLift)?.center else { return }
            let normalized = MobileSessionPreferences.normalizedMouseCenter(center, in: controlsFrame.size)
            session.editSessionPreferences { $0.collapsedMouseCenter = normalized }
            return
        }
        guard draggedMouseBarCenter != nil else { return }
        defer { draggedMouseBarCenter = nil }
        guard completed, !fixedMousePointer, !mouseBarFollowsPointer,
              let center = virtualMouseLayout(keyboardLift: keyboardLift)?.center else { return }
        let normalized = MobileSessionPreferences.normalizedMouseCenter(center, in: controlsFrame.size)
        session.editSessionPreferences { $0.manualMouseBarCenter = normalized }
    }

    private func virtualMouseLayout(keyboardLift: CGFloat) -> VirtualMouseLayout? {
        let visible = gameActive ? session.preferences.gameMouseVisible : session.preferences.virtualMouseVisible
        guard !session.viewOnly, visible, session.hasVideoFrame,
              !controlsFrame.isEmpty, let rect = viewportVideoRect
        else { return nil }
        // Controls respect the safe area. The video can extend under the system bars.
        let surface = surfaceFrame.offsetBy(dx: -controlsFrame.minX, dy: -controlsFrame.minY)
        let displayedVideo = rect.offsetBy(dx: 0, dy: -keyboardLift)
        let video = displayedVideo.offsetBy(dx: surface.minX, dy: surface.minY)
        var keyboard: CGRect?
        if keyboardInputVisible && keyboardMode != .system {
            let size = keyboardPanelSize(in: controlsFrame.size)
            let center = keyboardCenter(in: controlsFrame.size, panelSize: size)
            keyboard = CGRect(x: center.x - size.width / 2, y: center.y - size.height / 2,
                              width: size.width, height: size.height)
        } else if keyboardInputVisible && (fixedMousePointer || mouseBarFollowsPointer) {
            keyboard = keyboardGeometry.coveredFrames.reduce(CGRect.null) { $0.union($1) }
                .offsetBy(dx: surface.minX, dy: surface.minY)
        }
        let targetBounds = session.nativeTouchEnabled && !fixedMousePointer && !mouseBarFollowsPointer
            ? RemoteVideoGeometry.visiblePointerBounds(video: displayedVideo,
                                                       surfaceSize: surfaceFrame.size)
            : RemoteMouseInput.desktopBounds
        let isCompactMouse = min(controlsFrame.width, controlsFrame.height) < 540
        return VirtualMouseLayout(video: video, surface: surface, controls: controlsFrame.size, keyboard: keyboard,
                                  target: fixedMousePointer ? nil : mouseInput.virtualPointer,
                                  fixedPicture: session.nativeTouchEnabled || !RemoteVideoGeometry.canPanForPointer(
                                      scale: viewport.scale, fixedPicture: session.preferences.fixedPicture),
                                  fixedPointer: fixedMousePointer,
                                  followsPointer: mouseBarFollowsPointer,
                                  fillScreen: session.preferences.fillScreen,
                                  manualCenter: draggedMouseBarCenter ?? MobileSessionPreferences.resolvedMouseCenter(session.preferences.manualMouseBarCenter, in: controlsFrame.size),
                                  collapsedCenter: draggedCollapsedMouseCenter ?? MobileSessionPreferences.resolvedMouseCenter(session.preferences.collapsedMouseCenter, in: controlsFrame.size),
                                  targetBounds: targetBounds,
                                  expanded: session.preferences.virtualMouseExpanded,
                                  isCompact: isCompactMouse)
    }

    private func showHudToast(_ message: String) {
        hudToastTask?.cancel()
        hudToastMessage = message
        hudToastTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 2_200_000_000)
            if !Task.isCancelled {
                hudToastMessage = nil
            }
        }
    }

    private func pasteLocalClipboardToRemote() {
        guard let text = session.localClipboardText(), !text.isEmpty else {
            showHudToast(NSLocalizedString("剪贴板中没有文本", comment: ""))
            return
        }
        if text.utf8.count <= 16 * 1024 && session.supportsTextInput {
            let ok = session.sendSystemTextEdit(deleting: 0, inserting: text)
            showHudToast(ok ? NSLocalizedString("已粘贴到远端", comment: "") : NSLocalizedString("粘贴失败，请重试", comment: ""))
        } else {
            let waitSec = min(0.45, 0.08 + Double(text.utf8.count) / 512.0 / 1000.0)
            let modifier: UInt = session.remotePlatform == .macos ? 0x5B : 0x11
            session.sendClipboard(text) { success in
                guard success, session.isConnected, !session.viewOnly else {
                    showHudToast(NSLocalizedString("粘贴失败，请重试", comment: ""))
                    return
                }
                DispatchQueue.main.asyncAfter(deadline: .now() + waitSec) {
                    guard session.isConnected, !session.viewOnly else { return }
                    session.sendKeyChord(0x56, modifiers: [modifier])
                }
                showHudToast(NSLocalizedString("已粘贴到远端", comment: ""))
            }
        }
    }

    private var dockedKeyboard: some View {
        GeometryReader { proxy in
            let containerSize = CGSize(width: proxy.size.width,
                                       height: proxy.size.height + proxy.safeAreaInsets.bottom)
            let windowSize = CGSize(
                width: proxy.size.width + proxy.safeAreaInsets.leading + proxy.safeAreaInsets.trailing,
                height: containerSize.height + proxy.safeAreaInsets.top)
            let panelSize = keyboardPanelSize(in: containerSize,
                                             bottomInset: proxy.safeAreaInsets.bottom,
                                             windowSize: windowSize)
            remoteKeyboardPanel(bottomInset: proxy.safeAreaInsets.bottom,
                                fullKeyboard: panelSize.width >= RemoteKeyboardMetrics.fullKeyboardWidth)
                .frame(width: panelSize.width, height: panelSize.height)
                .frame(maxWidth: .infinity)
                .background(RemoteKeyboardPalette.background.ignoresSafeArea(.container, edges: .horizontal))
                .reportPrivacyControlFrame()
                .background(RemoteKeyboardPanelFrame(geometry: keyboardGeometry))
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { _ in
                    keyboardGeometry.refreshCoveredFrames()
                }
                .onDisappear { keyboardGeometry.refreshCoveredFrames() }
                .position(keyboardCenter(in: containerSize, panelSize: panelSize))
                .transaction { transaction in
                    transaction.animation = nil
                }
        }
        .ignoresSafeArea(.keyboard)
    }

    private func returnToSystemKeyboard() {
        previousKeyboardMode = keyboardMode
        animateSystemKeyboardPresentation = false
        waitingForSystemKeyboard = true
        keyboardMode = .system
    }

    private func remoteKeyboardPanel(bottomInset: CGFloat, fullKeyboard: Bool) -> some View {
        Group {
            if keyboardMode == .shortcuts || (waitingForSystemKeyboard && previousKeyboardMode == .shortcuts) {
                RemoteShortcutPanel(store: shortcutStore, session: session,
                    systemKeyboard: returnToSystemKeyboard,
                    computerKeyboard: { previousKeyboardMode = .computer; keyboardMode = .computer },
                    pasteClipboard: pasteLocalClipboardToRemote,
                    dismiss: { keyboardInputVisible = false },
                    manage: {
                        mouseInput.releaseAll()
                        keyboardInputVisible = false
                        statusMenuVisible = false
                        shortcutManagerPlatform = session.remotePlatform.rawValue
                        shortcutManagerVisible = true
                    })
            } else {
                RemoteComputerKeyboard(session: session, inputContext: systemKeyboardContext,
                    fullKeyboard: fullKeyboard,
                    switchKeyboard: returnToSystemKeyboard,
                    showShortcuts: { previousKeyboardMode = .shortcuts; keyboardMode = .shortcuts },
                    pasteClipboard: pasteLocalClipboardToRemote,
                    dismiss: { keyboardInputVisible = false })
            }
        }
        .padding(.bottom, bottomInset)
        .background(RemoteKeyboardPalette.background)
    }

    private func keyboardPanelSize(in containerSize: CGSize,
                                   bottomInset: CGFloat = 0,
                                   windowSize: CGSize? = nil) -> CGSize {
        let isPad = UIDevice.current.userInterfaceIdiom == .pad
        let width = isPad ? containerSize.width : min(780, containerSize.width)
        let nativeHeight = keyboardGeometry.panelHeight(in: windowSize ?? containerSize,
                                                        bottomInset: bottomInset)
        // A floating or hardware keyboard can leave us with no docked height,
        // or only a small accessory bar. Never squeeze the iPad rows to fit it.
        var minimum = isPad ? RemoteKeyboardMetrics.minimumPadHeight(width: width, bottomInset: bottomInset) : 0
        if !isPad && containerSize.width > containerSize.height && containerSize.height <= 450 {
            let isShortcutTab = keyboardMode == .shortcuts || (waitingForSystemKeyboard && previousKeyboardMode == .shortcuts)
            if isShortcutTab {
                minimum = 220 + bottomInset
            } else {
                // 紧凑横屏保底：保证 6 行「符号功能」每行高度 >= 26pt。
                let keybed = 6 * 26 + 5 * RemoteKeyboardMetrics.rowSpacing + 2 * RemoteKeyboardMetrics.panelPadding
                minimum = RemoteKeyboardInputBar.barHeight + 4 + RemoteKeyboardMetrics.tabHeight + keybed + bottomInset
            }
        }
        return CGSize(width: max(0, width), height: min(containerSize.height, max(nativeHeight, minimum)))
    }

    private func keyboardCenter(in containerSize: CGSize,
                                panelSize: CGSize) -> CGPoint {
        CGPoint(x: containerSize.width / 2,
                y: containerSize.height - panelSize.height / 2)
    }

    private func constrainedOrbCenter(_ point: CGPoint, in size: CGSize,
                                      translation: CGSize = .zero) -> CGPoint {
        // Global touch coordinates are physical, while SwiftUI mirrors placement in RTL.
        let dx = layoutDirection == .rightToLeft ? -translation.width : translation.width
        let horizontalMargin = min(Self.orbDiameter / 2, size.width / 2)
        let verticalMargin = min(MobileSessionPreferences.OrbPlacement.margin, size.height / 2)
        return CGPoint(
            x: min(max(point.x + dx, horizontalMargin), size.width - horizontalMargin),
            y: min(max(point.y + translation.height, verticalMargin), size.height - verticalMargin)
        )
    }

    private func privacyBanner(in proxy: GeometryProxy, orb: CGPoint) -> some View {
        let frame = proxy.frame(in: .global)
        let bottom = session.hasVideoFrame ? videoBottom.map { $0 - frame.minY } : nil
        var limit = proxy.size.height
        if keyboardInputVisible && keyboardMode == .system && !waitingForSystemKeyboard {
            // The safe area ends at the system keyboard. Its input bar sits above it.
            limit -= keyboardGeometry.systemInputBar?.intrinsicContentSize.height ?? RemoteKeyboardInputBar.barHeight
        }
        var controls = privacyControlFrames.map { $0.offsetBy(dx: -frame.minX, dy: -frame.minY) }
        controls.append(CGRect(x: orb.x - 27, y: orb.y - 27, width: 54, height: 54))
        let warning = session.visiblePrivacyWarning
        return PrivacyWarningLayout(videoBottom: bottom, limit: limit, controls: controls) {
            HStack(spacing: 0) {
                Image(systemName: "eye").font(.system(size: 18))
                    .foregroundStyle(MobileTheme.statusOrange).accessibilityHidden(true)
                Text(warning).font(.subheadline).foregroundStyle(.white)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.leading, 10).padding(.vertical, 9)
                Button(action: session.dismissPrivacyWarning) {
                    Image(systemName: "xmark").font(.system(size: 14, weight: .medium))
                        .foregroundStyle(.white.opacity(0.8))
                        .frame(width: 48, height: 48).contentShape(Rectangle())
                }
                .buttonStyle(.plain).accessibilityLabel(NSLocalizedString("知道了", comment: ""))
            }
            .padding(.leading, 14)
            .background {
                RoundedRectangle(cornerRadius: 14).fill(MobileTheme.glassSurface)
                    .onTapGesture {} // Consume taps on the banner before they reach the remote desktop.
            }
            .overlay { RoundedRectangle(cornerRadius: 14).strokeBorder(MobileTheme.glassHairline).allowsHitTesting(false) }
            .id(warning)
            .onAppear { UIAccessibility.post(notification: .announcement, argument: warning) }
        }
    }

}

private enum RemoteKeyboardKeyStyle {
    case character
    case special
}

private struct RemoteKeyboardKeyCap: View {
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    let title: String?
    let symbol: String?
    let style: RemoteKeyboardKeyStyle
    let active: Bool
    var rowHeight: CGFloat? = nil
    let action: () -> Void

    private var clampedLabelSize: CGFloat {
        guard let rowHeight else { return labelFontSize }
        return min(labelFontSize, max(9, rowHeight * 0.58))
    }

    var body: some View {
        let baseFont = clampedLabelSize
        let iconSize = rowHeight.map { min(17, max(10, $0 * 0.56)) } ?? 17
        let subFont = rowHeight.map { min(10, max(7, $0 * 0.34)) } ?? 10
        Button(action: action) {
            Group {
                if let symbol {
                    Image(systemName: symbol)
                        .font(.system(size: iconSize, weight: .regular))
                } else if let title, title.contains("\n") {
                    let legends = title.components(separatedBy: "\n")
                    if verticalSizeClass == .compact {
                        HStack(spacing: 3) {
                            Text(legends[1]).font(.system(size: rowHeight.map { min(17, max(9, $0 * 0.56)) } ?? 17))
                            Text(legends[0]).font(.system(size: subFont))
                                .foregroundStyle(FloatingGlass.textSecondary)
                        }
                    } else {
                        VStack(spacing: 0) {
                            Text(legends[0])
                                .font(.system(size: subFont))
                                .foregroundStyle(FloatingGlass.textSecondary)
                            Text(legends[1])
                                .font(.system(size: rowHeight.map { min(18, max(10, $0 * 0.54)) } ?? 18))
                        }
                    }
                } else {
                    Text(title ?? "")
                        .font(.system(size: baseFont,
                                      weight: .regular))
                        .multilineTextAlignment(.center)
                        .lineLimit(1)
                        .minimumScaleFactor(0.62)
                }
            }
            .foregroundStyle(active ? RemoteKeyboardPalette.activeText : RemoteKeyboardPalette.keyText)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(RemoteKeyboardPressStyle(backgroundColor: backgroundColor))
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    private var labelFontSize: CGFloat {
        guard let title else { return 14 }
        switch title.count {
        case 0...1: return 20
        case 2...3: return 14
        default: return 14
        }
    }

    private var backgroundColor: Color {
        if active { return RemoteKeyboardPalette.activeKey }
        switch style {
        case .character: return RemoteKeyboardPalette.characterKey
        case .special: return RemoteKeyboardPalette.specialKey
        }
    }
}

/// Allows slight drift past the key edge while tracking the original finger. The SwiftUI
/// button underneath remains the single-press action for accessibility.
private struct RemoteDeleteKeyTouch: UIViewRepresentable {
    let changed: (Bool) -> Void

    final class Surface: UIControl {
        private let trackingSlop: CGFloat = 8
        var changed: ((Bool) -> Void)?
        private var pressed = false

        override func beginTracking(_ touch: UITouch, with event: UIEvent?) -> Bool {
            pressed = true
            backgroundColor = UIColor.label.withAlphaComponent(0.16)
            changed?(true)
            return true
        }

        override func continueTracking(_ touch: UITouch, with event: UIEvent?) -> Bool {
            let trackingBounds = bounds.insetBy(dx: -trackingSlop, dy: -trackingSlop)
            if trackingBounds.contains(touch.location(in: self)) { return true }
            finishPress()
            return false
        }

        override func endTracking(_ touch: UITouch?, with event: UIEvent?) { finishPress() }
        override func cancelTracking(with event: UIEvent?) { finishPress() }
        override func didMoveToWindow() {
            super.didMoveToWindow()
            if window == nil { finishPress() }
        }

        private func finishPress() {
            guard pressed else { return }
            pressed = false
            backgroundColor = .clear
            changed?(false)
        }
    }

    func makeUIView(context: Context) -> Surface {
        let view = Surface()
        view.layer.cornerRadius = RemoteKeyboardMetrics.cornerRadius
        view.isAccessibilityElement = false
        return view
    }

    func updateUIView(_ view: Surface, context: Context) { view.changed = changed }
}

private struct RemoteKeyboardPressStyle: ButtonStyle {
    let backgroundColor: Color

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background {
                RoundedRectangle(cornerRadius: RemoteKeyboardMetrics.cornerRadius,
                                 style: .continuous)
                    .fill(configuration.isPressed
                          ? RemoteKeyboardPalette.pressedKey : backgroundColor)
                    .shadow(color: RemoteKeyboardPalette.keyShadow, radius: 0, y: 1)
            }
    }
}

private final class RemoteKeyboardFeedback: ObservableObject {
    private var generator: UIImpactFeedbackGenerator?

    func prepare() {
        if generator == nil { generator = UIImpactFeedbackGenerator(style: .light) }
        generator?.prepare()
    }

    func keyPressed() {
        let generator = generator ?? UIImpactFeedbackGenerator(style: .light)
        self.generator = generator
        generator.impactOccurred(intensity: 1.0)
        // Keep rapid typing responsive without repeatedly allocating generators.
        generator.prepare()
    }

    func stop() {
        generator = nil
    }
}

private enum RemoteComputerKeyAction {
    case stroke(UInt)
    case modifier(UInt)
    case windowsStart
    case switchKeyboard
    case dismiss
}

private struct RemoteComputerKey {
    let title: String?
    let symbol: String?
    private(set) var width: CGFloat
    let style: RemoteKeyboardKeyStyle
    let action: RemoteComputerKeyAction

    init(_ title: String,
         _ keyCode: UInt,
         width: CGFloat = 1,
         isModifier: Bool = false,
         style: RemoteKeyboardKeyStyle? = nil) {
        self.title = title
        self.symbol = nil
        self.width = width
        self.style = style ?? (isModifier ? .special : .character)
        self.action = isModifier ? .modifier(keyCode) : .stroke(keyCode)
    }

    init(_ title: String,
         width: CGFloat = 1,
         style: RemoteKeyboardKeyStyle = .special,
         action: RemoteComputerKeyAction) {
        self.title = title
        self.symbol = nil
        self.width = width
        self.style = style
        self.action = action
    }

    init(symbol: String,
         _ keyCode: UInt,
         width: CGFloat = 1,
         isModifier: Bool = false,
         style: RemoteKeyboardKeyStyle? = nil) {
        self.title = nil
        self.symbol = symbol
        self.width = width
        self.style = style ?? (isModifier ? .special : .character)
        self.action = isModifier ? .modifier(keyCode) : .stroke(keyCode)
    }

    init(symbol: String,
         width: CGFloat = 1,
         style: RemoteKeyboardKeyStyle = .special,
         action: RemoteComputerKeyAction) {
        self.title = nil
        self.symbol = symbol
        self.width = width
        self.style = style
        self.action = action
    }

    var accessibilityLabel: String {
        if let title { return title.replacingOccurrences(of: "\n", with: " ") }
        switch symbol {
        case "shift": return "Shift"
        case "delete.left": return NSLocalizedString("退格", comment: "")
        default: return NSLocalizedString("键盘操作", comment: "")
        }
    }

    func sized(_ width: CGFloat) -> Self {
        var key = self
        key.width = width
        return key
    }

    func character(shift: Bool) -> String? {
        guard case let .stroke(code) = action, let title else { return nil }
        if (0x41...0x5A).contains(code) { return shift ? title : title.lowercased() }
        let labels = title.components(separatedBy: "\n")
        return labels.count == 2 ? labels[shift ? 0 : 1] : nil
    }

    var modifierCode: UInt? {
        if case let .modifier(keyCode) = action { return keyCode }
        return nil
    }
}

private enum RemoteComputerKeyboardPage: String, CaseIterable {
    case input = "字母数字"
    case controls = "符号功能"
}

private enum RemoteComputerKeys {
    typealias Key = RemoteComputerKey

    private static let digits: [Key] = [
        .init("!\n1", 0x31), .init("@\n2", 0x32), .init("#\n3", 0x33),
        .init("$\n4", 0x34), .init("%\n5", 0x35), .init("^\n6", 0x36),
        .init("&\n7", 0x37), .init("*\n8", 0x38), .init("(\n9", 0x39),
        .init(")\n0", 0x30)
    ]
    private static func letters(_ row: String) -> [Key] {
        row.utf8.map { Key(String(UnicodeScalar($0)), UInt($0)) }
    }
    private static let upper = letters("QWERTYUIOP")
    private static let middle = letters("ASDFGHJKL")
    private static let lower = letters("ZXCVBNM")
    private static let grave = Key("~\n`", 0xC0)
    private static let numberSymbols = [Key("_\n-", 0xBD), Key("+\n=", 0xBB)]
    private static let brackets = [Key("{\n[", 0xDB), Key("}\n]", 0xDD)]
    private static let backslash = Key("|\n\\", 0xDC)
    private static let quotes = [Key(":\n;", 0xBA), Key("\"\n'", 0xDE)]
    private static let punctuation = [Key("<\n,", 0xBC), Key(">\n.", 0xBE), Key("?\n/", 0xBF)]
    private static let functions = (1...12).map { Key("F\($0)", 0x6F + UInt($0)) }
    private static let escape = Key("Esc", 0x1B, style: .special)
    private static let tab = Key("Tab", 0x09, style: .special)
    private static let caps = Key("Caps", 0x14)
    private static let insert = Key("Ins", 0x2D)
    private static let delete = Key("Del", 0x2E)
    private static let home = Key("Home", 0x24)
    private static let end = Key("End", 0x23)
    private static let pageUp = Key("PgUp", 0x21)
    private static let pageDown = Key("PgDn", 0x22)
    private static let left = Key("←", 0x25)
    private static let up = Key("↑", 0x26)
    private static let down = Key("↓", 0x28)
    private static let right = Key("→", 0x27)
    private static let shift = Key(symbol: "shift", 0x10, isModifier: true)
    private static let backspace = Key(symbol: "delete.left", 0x08, style: .special)
    private static let space = Key(NSLocalizedString("空格", comment: ""), 0x20, width: 2.6)
    private static let enter = Key(NSLocalizedString("回车", comment: ""), 0x0D, width: 1.4, style: .special)

    static let toolbar = [escape] + functions
    private static let symbols = [grave] + numberSymbols + brackets + [backslash] + quotes + punctuation
    private static let input = [digits, upper, middle, [shift] + lower + [backspace]]
    static let inputEdgeKeyCount = CGFloat(lower.count + 2)

    static func rows(page: RemoteComputerKeyboardPage, compact: Bool, fullKeyboard: Bool,
                     modifiers: [Key]) -> [[Key]] {
        if fullKeyboard {
            // Each row spans 16 key widths, including the navigation column.
            let modifierWidth: CGFloat = 6 / CGFloat(modifiers.count)
            return [
                [grave] + digits + numberSymbols + [backspace.sized(2), delete],
                [tab.sized(1.5)] + upper + brackets + [backslash.sized(1.5), home],
                [caps.sized(1.75)] + middle + quotes + [enter.sized(2.25), end],
                [shift.sized(2)] + lower + punctuation + [shift, up, insert, pageUp],
                modifiers.map { $0.sized(modifierWidth) } + [space.sized(6), left, down, right, pageDown]
            ]
        }
        let common = modifiers + [space, enter]
        if page == .input { return input + [common] }
        let functionRows = compact ? [functions] : [Array(functions.prefix(6)), Array(functions.suffix(6))]
        return [symbols] + functionRows + [
            [escape, tab, caps, insert, delete, home, end],
            [shift, left, up, down, right, pageUp, pageDown, backspace],
            common
        ]
    }
}

private struct RemoteComputerKeyboard: View {
    @ObservedObject var session: RemoteSessionModel
    let inputContext: RemoteKeyboardInputContext
    let fullKeyboard: Bool
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @Environment(\.scenePhase) private var scenePhase
    @State private var deleteRepeat: RemoteDeleteRepeat?
    @StateObject private var feedback = RemoteKeyboardFeedback()
    let switchKeyboard: () -> Void
    let showShortcuts: () -> Void
    var pasteClipboard: (() -> Void)? = nil
    let dismiss: () -> Void
    @State private var activeModifiers: Set<UInt> = []
    @State private var page: RemoteComputerKeyboardPage = .input

    private var modifierKeys: [RemoteComputerKey] {
        let platform = session.remotePlatform.rawValue
        var keys = [RemoteComputerKey("Ctrl", 0x11, isModifier: true)]
        if session.remotePlatform == .windows {
            keys.append(.init("Win", action: .windowsStart))
            keys.append(.init("Win+", 0x5B, isModifier: true))
        } else {
            keys.append(.init(RemoteShortcut.modifierName(91, platform: platform), 0x5B, isModifier: true))
        }
        keys.append(.init(RemoteShortcut.modifierName(18, platform: platform), 0x12, isModifier: true))
        return keys
    }

    var body: some View {
        VStack(spacing: 0) {
            RemoteKeyboardToolbar(
                activeTab: .computer,
                selectSystem: {
                    feedback.keyPressed()
                    releaseModifiers()
                    switchKeyboard()
                },
                selectShortcuts: {
                    feedback.keyPressed()
                    releaseModifiers()
                    showShortcuts()
                },
                selectComputer: {},
                pasteClipboard: pasteClipboard,
                dismiss: {
                    feedback.keyPressed()
                    releaseModifiers()
                    dismiss()
                },
                dismissAccessibilityLabel: NSLocalizedString("收起电脑键盘", comment: "")
            )

            if fullKeyboard {
                RemoteComputerKeyboardRow(keys: RemoteComputerKeys.toolbar,
                    activeModifiers: activeModifiers, action: handleKey, deleteTouch: handleDeleteTouch)
                    .frame(height: 36)
                    .padding(.horizontal, RemoteKeyboardMetrics.panelPadding)
                    .padding(.top, 4)
            } else {
                pageTabs
                    .padding(.horizontal, RemoteKeyboardMetrics.panelPadding)
                    .padding(.top, 4)
            }

            GeometryReader { proxy in
                let rows = RemoteComputerKeys.rows(page: page, compact: verticalSizeClass == .compact,
                                                   fullKeyboard: fullKeyboard, modifiers: modifierKeys)
                let spacing = RemoteKeyboardMetrics.rowSpacing
                let rowCount = max(1, rows.count)
                let rowHeight = max(0, (proxy.size.height - CGFloat(rowCount - 1) * spacing) / CGFloat(rowCount))
                let upperCount = rows.count - 2
                let edgeCount = RemoteComputerKeys.inputEdgeKeyCount
                let edgeWidth = max(0, proxy.size.width -
                    (edgeCount - 1) * RemoteKeyboardMetrics.keySpacing) / edgeCount

                VStack(spacing: spacing) {
                    ForEach(Array(rows.enumerated()), id: \.offset) { index, row in
                        RemoteComputerKeyboardRow(
                            keys: row,
                            activeModifiers: activeModifiers,
                            action: handleKey, deleteTouch: handleDeleteTouch,
                            fullKeyboard: fullKeyboard,
                            fixedEdgeWidth: !fullKeyboard && index == upperCount ? edgeWidth : nil,
                            rowHeight: rowHeight
                        )
                        .frame(height: rowHeight)
                    }
                }
                .frame(width: proxy.size.width, height: proxy.size.height)
            }
            .padding(RemoteKeyboardMetrics.panelPadding)
        }
        .preferredColorScheme(.dark)
        .foregroundStyle(RemoteKeyboardPalette.keyText)
        .buttonStyle(.plain)
        .background(RemoteKeyboardPalette.background)
        .onValueChange(of: scenePhase) { if $0 != .active { stopDeleteRepeat() } }
        .onAppear { feedback.prepare() }
        .onDisappear {
            releaseModifiers()
            feedback.stop()
        }
    }

    private var pageTabs: some View {
        HStack(spacing: 6) {
            ForEach(RemoteComputerKeyboardPage.allCases, id: \.self) { item in
                Button {
                    guard page != item else { return }
                    feedback.keyPressed()
                    stopDeleteRepeat()
                    page = item
                } label: {
                    Text(NSLocalizedString(item.rawValue, comment: ""))
                        .font(.system(size: 14, weight: page == item ? .semibold : .regular))
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(page == item ? RemoteKeyboardPalette.specialKey : .clear,
                                    in: RoundedRectangle(cornerRadius: 6))
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(String(format: NSLocalizedString("%1$@键盘页", comment: ""), NSLocalizedString(item.rawValue, comment: "")))
                .accessibilityAddTraits(page == item ? .isSelected : [])
            }
        }
        .frame(height: RemoteKeyboardMetrics.tabHeight)
    }

    private func handleKey(_ key: RemoteComputerKey) {
        feedback.keyPressed()
        switch key.action {
        case .windowsStart:
            activeModifiers.removeAll()
            session.sendKeyStroke(0x5B)
        case let .modifier(keyCode):
            if activeModifiers.contains(keyCode) {
                activeModifiers.remove(keyCode)
            } else {
                activeModifiers.insert(keyCode)
            }
        case let .stroke(keyCode):
            inputContext.remoteFocusWillChange()
            if session.supportsTextInput && !session.prefersImeKeys && !session.preferences.gameMode,
               activeModifiers.isSubset(of: [0x10]),
               inputContext.physicalKeyboard?.shortcutHeld != true,
               let text = key.character(shift: activeModifiers.contains(0x10)) {
                _ = session.sendSystemTextEdit(deleting: 0, inserting: text)
            } else {
                session.sendKeyChord(keyCode, modifiers: Array(activeModifiers))
            }
            activeModifiers.removeAll()
        case .switchKeyboard:
            releaseModifiers()
            switchKeyboard()
        case .dismiss:
            releaseModifiers()
            dismiss()
        }
    }

    private func handleDeleteTouch(_ code: UInt, _ pressed: Bool) {
        guard pressed else {
            if deleteRepeat?.code == code { stopDeleteRepeat() }
            return
        }
        stopDeleteRepeat()
        let modifiers = Array(activeModifiers)
        activeModifiers.removeAll()
        feedback.keyPressed()
        session.sendKeyChord(code, modifiers: modifiers)
        deleteRepeat = RemoteDeleteRepeat(code: code) { [session] in
            session.sendKeyChord(code, modifiers: modifiers)
        }
    }

    private func stopDeleteRepeat() {
        deleteRepeat?.cancel()
        deleteRepeat = nil
    }

    private func releaseModifiers() {
        stopDeleteRepeat()
        activeModifiers.removeAll()
    }
}

private struct RemoteComputerKeyboardRow: View {
    let keys: [RemoteComputerKey]
    let activeModifiers: Set<UInt>
    let action: (RemoteComputerKey) -> Void
    let deleteTouch: (UInt, Bool) -> Void
    var fullKeyboard = false
    var fixedEdgeWidth: CGFloat? = nil
    var rowHeight: CGFloat? = nil

    var body: some View {
        GeometryReader { proxy in
            let spacing = RemoteKeyboardMetrics.keySpacing
            let edgeWidth = keys.count > 2 ? fixedEdgeWidth : nil
            let flexibleKeys = edgeWidth == nil ? keys[...] : keys.dropFirst().dropLast()
            let totalWidth = flexibleKeys.reduce(CGFloat.zero) { $0 + $1.width }
            let keySpace = max(0, proxy.size.width -
                               2 * (edgeWidth ?? 0) -
                               CGFloat(max(0, keys.count - 1)) * spacing)
            // A wide PC key also spans the gaps between the columns it occupies.
            // This aligns the arrows and navigation keys across unequal rows.
            let unitWidth = fullKeyboard ? (proxy.size.width + spacing) / totalWidth : keySpace / totalWidth

            HStack(spacing: spacing) {
                ForEach(Array(keys.enumerated()), id: \.offset) { index, key in
                    let width = max(0, unitWidth * key.width - (fullKeyboard ? spacing : 0))
                    let isEdge = index == 0 || index == keys.count - 1
                    let isActive = key.modifierCode.map(activeModifiers.contains) ?? false
                    let visibleSymbol = isActive && key.symbol == "shift"
                        ? "shift.fill" : key.symbol
                    RemoteKeyboardKeyCap(
                        title: key.title,
                        symbol: visibleSymbol,
                        style: key.style,
                        active: isActive,
                        rowHeight: rowHeight
                    ) {
                        action(key)
                    }
                    .frame(width: isEdge ? (edgeWidth ?? width) : width)
                    .overlay {
                        if case let .stroke(code) = key.action, code == 0x08 || code == 0x2E {
                            RemoteDeleteKeyTouch { deleteTouch(code, $0) }
                                .accessibilityHidden(true)
                        }
                    }
                    .accessibilityLabel(key.accessibilityLabel)
                }
            }
            .frame(width: proxy.size.width, height: proxy.size.height)
        }
        // These rows reproduce the physical PC keyboard layout.
        .environment(\.layoutDirection, .leftToRight)
        .frame(maxHeight: .infinity)
    }
}

private struct CrossDeskStatusOrb: View {
    let isExpanded: Bool
    var connected: Bool = false
    var privacyActive: Bool = false

    private static let appIcon: UIImage? = {
        let primaryIcon = (Bundle.main.infoDictionary?["CFBundleIcons"]
            as? [String: Any])?["CFBundlePrimaryIcon"] as? [String: Any]
        let iconName = primaryIcon?["CFBundleIconName"] as? String
        let iconFiles = primaryIcon?["CFBundleIconFiles"] as? [String]
        return iconName.flatMap(UIImage.init(named:))
            ?? iconFiles?.last.flatMap(UIImage.init(named:))
            ?? UIImage(named: "AppIcon")
    }()

    private var indicatorColor: Color {
        if privacyActive { return MobileTheme.statusOrange }
        return connected ? MobileTheme.statusGreen : MobileTheme.statusOrange
    }

    var body: some View {
        ZStack(alignment: .bottomTrailing) {
            Circle()
                .fill(MobileTheme.surface.opacity(0.96))

            if let icon = Self.appIcon?.cgImage {
                Image(decorative: icon, scale: 1)
                    .resizable()
                    .scaledToFill()
                    .clipShape(Circle())
                    .padding(4)
            } else {
                Image(systemName: "desktopcomputer")
                    .font(.system(size: 22, weight: .semibold))
                    .foregroundStyle(MobileTheme.accent)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }

            // 连接状态 / 隐私屏指示小圆点
            Circle()
                .fill(indicatorColor)
                .frame(width: 14, height: 14)
                .overlay {
                    if privacyActive {
                        Image(systemName: "eye.slash.fill")
                            .font(.system(size: 6, weight: .bold))
                            .foregroundStyle(.white)
                    }
                }
                .overlay(Circle().stroke(MobileTheme.surface.opacity(0.96), lineWidth: 2))
                .accessibilityHidden(true)
        }
        .overlay {
            Circle()
                .stroke(Color.white.opacity(isExpanded ? 0.95 : 0.65),
                        lineWidth: isExpanded ? 2 : 1)
        }
        .compositingGroup()
        .accessibilityLabel(isExpanded ? NSLocalizedString("收起远程控制菜单", comment: "") : NSLocalizedString("展开远程控制菜单", comment: ""))
        .accessibilityValue(privacyActive ? NSLocalizedString("隐私屏已开启", comment: "")
                            : connected ? NSLocalizedString("已连接", comment: "")
                            : NSLocalizedString("未连接", comment: ""))
    }
}

/// Measure the menu before positioning it; no fixed height or later-frame
/// preference update is needed when changing pages, text size or orientation.
private struct FloatingMenuLayout: Layout {
    let orbCenter: CGPoint
    let panelWidth: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews,
                     cache: inout ()) -> CGSize {
        proposal.replacingUnspecifiedDimensions()
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize,
                       subviews: Subviews, cache: inout ()) {
        guard let menu = subviews.first else { return }
        let size = menu.sizeThatFits(ProposedViewSize(
            width: panelWidth, height: max(0, bounds.height - 16)))
        let preferredX = orbCenter.x > bounds.width / 2
            ? orbCenter.x - 39 - size.width / 2
            : orbCenter.x + 39 + size.width / 2
        let center = CGPoint(
            x: bounds.minX + min(max(preferredX, size.width / 2 + 8),
                                bounds.width - size.width / 2 - 8),
            y: bounds.minY + min(max(orbCenter.y, size.height / 2 + 8),
                                bounds.height - size.height / 2 - 8))
        menu.place(at: center, anchor: .center, proposal: ProposedViewSize(size))
    }
}

private struct PrivacyControlFrames: PreferenceKey {
    static let defaultValue: [CGRect] = []
    static func reduce(value: inout [CGRect], nextValue: () -> [CGRect]) {
        value.append(contentsOf: nextValue())
    }
}

extension View {
    func reportPrivacyControlFrame() -> some View {
        background {
            GeometryReader { proxy in
                Color.clear.preference(key: PrivacyControlFrames.self, value: [proxy.frame(in: .global)])
            }
        }
    }
}

private struct PrivacyWarningLayout: Layout {
    let videoBottom: CGFloat?
    let limit: CGFloat
    let controls: [CGRect]

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        proposal.replacingUnspecifiedDimensions()
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard let banner = subviews.first else { return }
        let gap: CGFloat = 12
        let size = banner.sizeThatFits(ProposedViewSize(width: min(500, max(1, bounds.width - 2 * gap)), height: nil))
        let lowest = min(bounds.height, limit) - size.height - gap
        let y = videoBottom.map { min($0 + gap, lowest) } ?? lowest
        var rect = CGRect(origin: CGPoint(x: (bounds.width - size.width) / 2, y: y), size: size)
        for control in controls.sorted(by: { $0.minY > $1.minY }) where rect.intersects(control) {
            rect.origin.y = control.minY - rect.height - gap
        }
        banner.place(at: CGPoint(x: bounds.midX, y: bounds.minY + max(0, rect.minY)),
                     anchor: .top, proposal: ProposedViewSize(size))
    }
}

private struct FloatingGlassDivider: View {
    var body: some View {
        Rectangle().fill(FloatingGlass.hairline).frame(height: 0.5)
    }
}

private extension View {
    /// 仅在 iOS 16.4+ 启用基于内容高度的弹性滚动，保持 iOS 16.0 最低部署版本兼容。
    @ViewBuilder func scrollBounceBasedOnSizeIfAvailable() -> some View {
        if #available(iOS 16.4, *) {
            scrollBounceBehavior(.basedOnSize)
        } else {
            self
        }
    }
}

struct FloatingGlassButtonStyle: ButtonStyle {
    var prominent = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline.weight(.medium))
            .foregroundStyle(prominent ? Color.white : FloatingGlass.textPrimary)
            .lineLimit(2)
            .minimumScaleFactor(0.8)
            .frame(maxWidth: .infinity, minHeight: 36)
            .padding(.horizontal, 8)
            .background(prominent ? FloatingGlass.accent : FloatingGlass.controlFill,
                        in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(prominent ? FloatingGlass.selectedBorder : FloatingGlass.controlBorder,
                                  lineWidth: 0.8)
            }
            .opacity(!isEnabled ? 0.42 : (configuration.isPressed ? 0.72 : 1))
    }
}

private struct FloatingSessionMenu: View {
    @ObservedObject var session: RemoteSessionModel
    @ObservedObject var floatingStore: FloatingKeymapStoreModel
    @Binding var page: FloatingMenuPage
    let gameActive: Bool
    let toggleViewOnly: () -> Void
    let toggleGame: () -> Void
    let editGameControls: () -> Void
    let toggleMouse: () -> Void
    let releaseMouse: () -> Void
    let pasteClipboard: () -> Void
    let showKeyboard: () -> Void
    let showShortcuts: () -> Void
    let chooseFile: () -> Void
    let editFloatingKeymap: () -> Void
    let close: () -> Void
    let disconnect: () -> Void

    @State private var clipboardDraft = ""
    @FocusState private var clipboardFocused: Bool
    @State private var sensitivityDraft: Double?
    private enum MappingSheet: Identifiable {
        case keyboard, floating
        var id: Int { self == .keyboard ? 1 : 2 }
    }
    @State private var activeMappingSheet: MappingSheet?
    @State private var endpointsExpanded = false
    @State private var displayedNetworkSnapshot: RemoteNetworkSnapshot
    @State private var displayedFrameSize: CGSize

    init(session: RemoteSessionModel,
         floatingStore: FloatingKeymapStoreModel,
         page: Binding<FloatingMenuPage>,
         gameActive: Bool,
         toggleViewOnly: @escaping () -> Void,
         toggleGame: @escaping () -> Void,
         editGameControls: @escaping () -> Void,
         toggleMouse: @escaping () -> Void,
         releaseMouse: @escaping () -> Void,
         pasteClipboard: @escaping () -> Void,
         showKeyboard: @escaping () -> Void,
         showShortcuts: @escaping () -> Void,
         chooseFile: @escaping () -> Void,
         editFloatingKeymap: @escaping () -> Void,
         close: @escaping () -> Void,
         disconnect: @escaping () -> Void) {
        self.session = session
        self.floatingStore = floatingStore
        self._page = page
        self.gameActive = gameActive
        self.toggleViewOnly = toggleViewOnly
        self.toggleGame = toggleGame
        self.editGameControls = editGameControls
        self.toggleMouse = toggleMouse
        self.releaseMouse = releaseMouse
        self.pasteClipboard = pasteClipboard
        self.showKeyboard = showKeyboard
        self.showShortcuts = showShortcuts
        self.chooseFile = chooseFile
        self.editFloatingKeymap = editFloatingKeymap
        self.close = close
        self.disconnect = disconnect
        // Render the first frame with real values instead of replacing empty
        // placeholders while the panel's insertion animation is running.
        _displayedNetworkSnapshot = State(initialValue: session.networkSnapshot)
        _displayedFrameSize = State(initialValue: session.frameSize)
    }

    var body: some View {
        // Prefer the full natural-height panel. Only use a scrolling body when
        // the available safe-area height cannot contain all of its content.
        ViewThatFits(in: .vertical) {
            if page != .browser && page != .clipboard && (page != .files || session.transfers.items.isEmpty) {
                panel(scrolls: false).fixedSize(horizontal: false, vertical: true)
            }
            panel(scrolls: true)
        }
        .sheet(item: $activeMappingSheet) { sheet in
            switch sheet {
            case .keyboard:
                KeyboardMappingSheet(session: session)
            case .floating:
                FloatingKeymapEditorSheet(
                    session: session,
                    store: floatingStore,
                    onOpenFullScreen: { editFloatingKeymap() },
                    onCloseOverlay: { floatingStore.save() }
                )
            }
        }
        .preferredColorScheme(.dark)
        .environment(\.colorScheme, .dark)
        .background(FloatingGlass.surface)
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .strokeBorder(FloatingGlass.hairline, lineWidth: 1)
                .allowsHitTesting(false)
        }
        .compositingGroup()
        .shadow(color: .black.opacity(0.42), radius: 20, y: 8)
        .onValueChange(of: page) { newPage in
            if newPage != .clipboard { clipboardFocused = false }
        }
        .task(id: session.selectedDisplay) {
            // Sample while the menu is open, including when video is idle.
            while !Task.isCancelled {
                displayedNetworkSnapshot = session.networkSnapshot
                if displayedNetworkSnapshot.report?.hasDirectEndpoints != true {
                    endpointsExpanded = false
                }
                displayedFrameSize = session.frameSize
                do {
                    try await Task.sleep(nanoseconds: 1_000_000_000)
                } catch {
                    return
                }
            }
        }
    }

    private func panel(scrolls: Bool) -> some View {
        VStack(spacing: 0) {
            menuHeader
            FloatingGlassDivider()
            if page == .browser {
                RemoteFileList(browser: session.remoteFiles) { page = .files }
                    .disabled(session.viewOnly || !session.isConnected)
            } else if scrolls {
                ScrollView {
                    menuContent
                        .padding(.horizontal, 12)
                        .padding(.top, 10)
                        .padding(.bottom, page == .controls ? 10 : 14)
                }
                .clipped()
                .scrollBounceBasedOnSizeIfAvailable()
                .id(page)
            } else {
                menuContent
                    .padding(.horizontal, 12)
                    .padding(.top, 10)
                    .padding(.bottom, page == .controls ? 10 : 14)
            }
            if page == .controls { disconnectButton }
        }
    }

    private var pageTitle: String {
        switch page {
        case .controls: return ""
        case .videoSettings: return NSLocalizedString("画面设置", comment: "")
        case .networkStats: return NSLocalizedString("网络状态", comment: "")
        case .clipboard: return NSLocalizedString("剪贴板", comment: "")
        case .files: return NSLocalizedString("文件传输", comment: "")
        case .browser: return NSLocalizedString("远端文件", comment: "")
        }
    }

    private static let appVersionText: String = {
        let short = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let build = (Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !short.isEmpty || !build.isEmpty else { return "v—" }
        let version = short.isEmpty ? "" : (short.lowercased().hasPrefix("v") ? short : "v\(short)")
        if build.isEmpty { return version }
        if version.isEmpty { return "v\(build)" }
        return "\(version) (\(build))"
    }()

    @ViewBuilder private var menuHeader: some View {
        VStack(spacing: 6) {
            HStack(spacing: 8) {
                if page != .controls {
                    Button {
                        page = page == .browser ? .files : .controls
                    } label: {
                        Image(systemName: "chevron.left")
                            .foregroundStyle(FloatingGlass.textPrimary)
                            .frame(width: 28, height: 32)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(page == .browser ? NSLocalizedString("文件传输", comment: "") :
                        NSLocalizedString("返回控制栏", comment: ""))
                    Text(pageTitle)
                        .font(page == .files || page == .browser ? .headline : .subheadline.weight(.semibold))
                        .foregroundStyle(FloatingGlass.textPrimary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                } else {
                    Circle()
                        .fill(session.isConnected ? FloatingGlass.success : FloatingGlass.warning)
                        .frame(width: 9, height: 9)
                    Text(session.connectionStatus)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(FloatingGlass.textPrimary)
                        .lineLimit(1)
                        .layoutPriority(1)
                }
                Spacer(minLength: 4)
                Text(Self.appVersionText)
                    .font(.system(size: 11, weight: .medium).monospacedDigit())
                    .foregroundStyle(FloatingGlass.textSecondary)
                    .lineLimit(1)
                    .fixedSize()
                    .padding(.horizontal, 7)
                    .padding(.vertical, 3)
                    .background(FloatingGlass.badgeFill, in: Capsule())
                    .overlay {
                        Capsule().strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.6)
                    }
                    .accessibilityLabel(NSLocalizedString("应用版本", comment: "") + " " + Self.appVersionText)
                Button(action: close) {
                    Image(systemName: "xmark.circle.fill")
                        .font(.title3)
                        .foregroundStyle(FloatingGlass.textSecondary)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(NSLocalizedString("关闭控制栏", comment: ""))
            }

            if page == .videoSettings, !session.videoSettingsFeedback.isEmpty {
                Group {
                    if session.videoSettings.failed {
                        Button(session.videoSettingsFeedback, action: session.retryVideoSettings)
                            .buttonStyle(.plain)
                            .foregroundStyle(FloatingGlass.accent)
                    } else {
                        Text(session.videoSettingsFeedback)
                    }
                }
                .font(.caption)
                .foregroundStyle(FloatingGlass.textSecondary)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
    }

    @ViewBuilder private var menuContent: some View {
        switch page {
        case .videoSettings:
            FloatingVideoSettings(session: session)
        case .files:
            filesContent
        case .browser:
            EmptyView()
        case .clipboard:
            clipboardContent
        case .networkStats:
            FloatingNetworkStatistics(snapshot: displayedNetworkSnapshot,
                                      platform: session.remotePlatform, version: session.remoteAppVersion,
                                      frameSize: displayedFrameSize,
                                      endpointsExpanded: $endpointsExpanded)
        case .controls:
            controlsContent
        }
    }

    // MARK: - 控制页

    @ViewBuilder private var controlsContent: some View {
        VStack(spacing: 10) {
            quickTiles
            floatingKeymapCard
            displayGroup
            inputGroup
            sessionGroup

            let privacyFeedback = session.privacyScreen.feedback(at: session.privacyClock)
            if !privacyFeedback.isEmpty {
                Text(privacyFeedback).font(.caption2).foregroundStyle(FloatingGlass.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            if !session.controlStatus.isEmpty {
                Text(session.controlStatus).font(.caption2).foregroundStyle(FloatingGlass.textSecondary)
            }
            if !session.clipboardStatus.isEmpty {
                Text(session.clipboardStatus).font(.caption2).foregroundStyle(FloatingGlass.textSecondary)
            }

            TransferSummary(transfers: session.transfers) { page = .files }
        }
    }

    private var quickTiles: some View {
        HStack(spacing: 7) {
            FloatingControlButton(title: NSLocalizedString("键盘", comment: ""),
                                  symbol: "keyboard",
                                  action: { if !session.viewOnly { showKeyboard() } })
                .disabled(session.viewOnly)
                .opacity(session.viewOnly ? 0.45 : 1)
            let mouseVisible = gameActive ? session.preferences.gameMouseVisible : session.preferences.virtualMouseVisible
            FloatingControlButton(title: NSLocalizedString("虚拟鼠标", comment: ""),
                                  symbol: "computermouse", selected: mouseVisible,
                                  action: toggleMouse)
                .disabled(session.viewOnly)
                .opacity(session.viewOnly ? 0.45 : 1)
            FloatingControlButton(title: NSLocalizedString("悬浮按键", comment: ""),
                                  symbol: "square.grid.3x3.topleft.filled",
                                  action: { if !session.viewOnly { editFloatingKeymap() } })
                .disabled(session.viewOnly)
                .opacity(session.viewOnly ? 0.45 : 1)
            FloatingControlButton(title: NSLocalizedString("画面设置", comment: ""),
                                  symbol: "slider.horizontal.3",
                                  action: { page = .videoSettings })
        }
    }

    private var floatingKeymapCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Image(systemName: "square.grid.3x3.topleft.filled")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(FloatingGlass.textPrimary)
                Text(NSLocalizedString("悬浮按键", comment: ""))
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(FloatingGlass.textPrimary)
                Spacer(minLength: 4)
                Toggle("", isOn: Binding(get: { floatingStore.state.enabled },
                                         set: { floatingStore.setEnabled($0) }))
                    .labelsHidden()
                    .tint(FloatingGlass.accent)
                    .scaleEffect(0.86)
            }
            HStack(spacing: 6) {
                Menu {
                    ForEach(floatingStore.state.profiles) { p in
                        Button {
                            floatingStore.selectProfile(p.id)
                        } label: {
                            if p.id == floatingStore.state.activeProfileId {
                                Label(p.name, systemImage: "checkmark")
                            } else {
                                Text(p.name)
                            }
                        }
                    }
                } label: {
                    HStack(spacing: 4) {
                        Text(floatingStore.activeProfile.name)
                            .font(.system(size: 12, weight: .medium))
                            .lineLimit(1)
                        Image(systemName: "chevron.up.chevron.down")
                            .font(.system(size: 9, weight: .semibold))
                    }
                    .foregroundStyle(FloatingGlass.textPrimary)
                    .padding(.horizontal, 9)
                    .frame(height: 32)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(FloatingGlass.inputFill, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: 9, style: .continuous)
                            .strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.8)
                    }
                }
                .buttonStyle(.plain)
                Button {
                    activeMappingSheet = .floating
                } label: {
                    Image(systemName: "list.bullet")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(FloatingGlass.textPrimary)
                        .frame(width: 32, height: 32)
                        .background(FloatingGlass.controlFill, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                        .overlay {
                            RoundedRectangle(cornerRadius: 9, style: .continuous)
                                .strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.8)
                        }
                }
                .buttonStyle(.plain)
                .accessibilityLabel(NSLocalizedString("管理悬浮按键方案", comment: ""))
            }
            HStack(spacing: 6) {
                Button(NSLocalizedString("全屏编辑", comment: "")) { editFloatingKeymap() }
                    .buttonStyle(FloatingGlassButtonStyle())
                Button(NSLocalizedString("上传", comment: "")) {
                    Task { @MainActor in session.uploadKeymapToRemoteHost() }
                }
                .buttonStyle(FloatingGlassButtonStyle())
                .disabled(session.keymapSyncInFlight || !session.isConnected || session.viewOnly)
                Button(NSLocalizedString("拉取", comment: "")) {
                    Task { @MainActor in session.fetchKeymapFromRemoteHost() }
                }
                .buttonStyle(FloatingGlassButtonStyle())
                .disabled(session.keymapSyncInFlight || !session.isConnected)
            }
            if floatingStore.saveFailed {
                Text(NSLocalizedString("悬浮按键方案过大或格式无效，未保存本次更改", comment: ""))
                    .font(.caption).foregroundStyle(FloatingGlass.error)
            }
        }
        .padding(10)
        .background(FloatingGlass.cardFill, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .strokeBorder(FloatingGlass.cardBorder, lineWidth: 0.8)
        }
    }

    private func menuGroup<Content: View>(_ title: String,
                                          @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title)
                .font(.system(size: 11, weight: .semibold))
                .foregroundStyle(FloatingGlass.textSecondary)
                .padding(.leading, 2)
            content()
                .padding(8)
                .background(FloatingGlass.cardFill, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .strokeBorder(FloatingGlass.cardBorder, lineWidth: 0.8)
                }
        }
    }

    private func modeChip(_ title: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: 11, weight: selected ? .semibold : .regular))
                .lineLimit(1)
                .minimumScaleFactor(0.85)
                .foregroundStyle(selected ? Color.white : FloatingGlass.textPrimary)
                .padding(.horizontal, 8)
                .frame(maxWidth: .infinity, minHeight: 32)
                .background(selected ? FloatingGlass.accent : FloatingGlass.controlFill,
                            in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 9, style: .continuous)
                        .strokeBorder(selected ? FloatingGlass.selectedBorder : FloatingGlass.controlBorder,
                                      lineWidth: 0.8)
                }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func orientationTitle(_ orientation: SessionOrientation) -> String {
        switch orientation {
        case .automatic: return NSLocalizedString("自动旋转", comment: "")
        case .portrait: return NSLocalizedString("竖屏", comment: "")
        case .landscapeLeft: return NSLocalizedString("左横", comment: "")
        case .landscapeRight: return NSLocalizedString("右横", comment: "")
        }
    }

    private func cycleOrientation() {
        let order: [SessionOrientation] = [.automatic, .portrait, .landscapeLeft, .landscapeRight]
        let current = session.preferences.orientation
        let next = order[((order.firstIndex(of: current) ?? 0) + 1) % order.count]
        session.editSessionPreferences { $0.orientation = next }
        if UIDevice.current.userInterfaceIdiom == .phone {
            AppOrientation.setSessionOrientation(next)
        }
    }

    private var displayGroup: some View {
        menuGroup(NSLocalizedString("显示", comment: "")) {
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 3), spacing: 6) {
                Menu {
                    ForEach(Array(session.displays.enumerated()), id: \.offset) { index, name in
                        Button {
                            releaseMouse()
                            session.selectDisplay(index)
                        } label: {
                            if index == session.selectedDisplay {
                                Label(name, systemImage: "checkmark")
                            } else {
                                Text(name)
                            }
                        }
                        .disabled(!session.canSelectDisplay(index))
                    }
                } label: {
                    FloatingControlLabel(title: NSLocalizedString("显示器", comment: ""),
                                         icon: Image(systemName: "display"))
                }
                .disabled(session.displayFixed)
                .buttonStyle(.plain)

                FloatingControlButton(title: NSLocalizedString("画面与高刷", comment: ""),
                                      symbol: "slider.horizontal.3",
                                      action: { page = .videoSettings })

                FloatingControlButton(title: NSLocalizedString("铺满全屏", comment: ""),
                                      symbol: "rectangle.inset.filled",
                                      selected: session.preferences.fillScreen) {
                    session.editSessionPreferences { $0.fillScreen.toggle() }
                }

                FloatingControlButton(title: orientationTitle(session.preferences.orientation),
                                      symbol: "rotate.right",
                                      selected: session.preferences.orientation != .automatic,
                                      action: cycleOrientation)

                FloatingControlButton(title: NSLocalizedString("仅观看", comment: ""),
                                      icon: Image(systemName: "display").overlay {
                                          Image(systemName: "eye.fill")
                                              .font(.system(size: 8))
                                              .offset(y: -1.25)
                                      },
                                      selected: session.viewOnly,
                                      action: toggleViewOnly)
                    .disabled(!session.isConnected)
                    .opacity(session.isConnected ? 1 : 0.45)
            }
        }
    }

    private var inputGroup: some View {
        menuGroup(NSLocalizedString("输入", comment: "")) {
            VStack(alignment: .leading, spacing: 8) {
                VStack(alignment: .leading, spacing: 5) {
                    Text(NSLocalizedString("触控模式", comment: ""))
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(FloatingGlass.textSecondary)
                    HStack(spacing: 6) {
                        modeChip(NSLocalizedString("相对鼠标", comment: ""),
                                 selected: session.preferences.mouseControlMode == .relative) {
                            session.editSessionPreferences { $0.mouseControlMode = .relative }
                        }
                        modeChip(NSLocalizedString("绝对鼠标", comment: ""),
                                 selected: session.preferences.mouseControlMode == .absolute) {
                            session.editSessionPreferences { $0.mouseControlMode = .absolute }
                        }
                        if session.supportsNativeTouch && !session.viewOnly {
                            modeChip(NSLocalizedString("原生触控", comment: ""),
                                     selected: session.nativeTouchEnabled) {
                                releaseMouse()
                                session.editSessionPreferences { $0.nativeTouch.toggle() }
                            }
                        }
                    }
                }
                VStack(alignment: .leading, spacing: 5) {
                    HStack {
                        Text(NSLocalizedString("指针灵敏度", comment: ""))
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(FloatingGlass.textSecondary)
                        Spacer()
                        Text("\(PointerBallistics.sensitivityPercent(sensitivityDraft ?? session.preferences.pointerSensitivity))%")
                            .font(.system(size: 11, weight: .medium).monospacedDigit())
                            .foregroundStyle(FloatingGlass.textPrimary)
                    }
                    Slider(value: Binding(
                        get: { sensitivityDraft ?? session.preferences.pointerSensitivity },
                        set: { sensitivityDraft = $0 }
                    ), in: PointerBallistics.minSensitivity...PointerBallistics.maxSensitivity,
                       step: Double(PointerBallistics.sliderStepPercent) / 100) { editing in
                        guard !editing else { return }
                        let value = sensitivityDraft ?? session.preferences.pointerSensitivity
                        session.editSessionPreferences { $0.pointerSensitivity = value }
                        sensitivityDraft = nil
                    }
                        .tint(FloatingGlass.accent)
                    HStack(spacing: 6) {
                        modeChip(NSLocalizedString("动态加速", comment: ""),
                                 selected: session.preferences.pointerAcceleration) {
                            session.editSessionPreferences { $0.pointerAcceleration.toggle() }
                        }
                        modeChip(NSLocalizedString("重置", comment: ""), selected: false) {
                            sensitivityDraft = nil
                            session.editSessionPreferences {
                                $0.pointerSensitivity = PointerBallistics.defaultSensitivity
                                $0.pointerAcceleration = PointerBallistics.defaultAcceleration
                            }
                        }
                    }
                }
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 3), spacing: 6) {
                    FloatingControlButton(title: NSLocalizedString("固定指针", comment: ""),
                                          icon: FixedPointerIcon(locked: session.preferences.fixedMousePointer),
                                          selected: session.preferences.fixedMousePointer) {
                        session.editSessionPreferences { $0.fixedMousePointer.toggle() }
                    }
                    FloatingControlButton(title: NSLocalizedString("跟随指针", comment: ""),
                                          icon: HStack(spacing: 1) {
                                              Image(systemName: "cursorarrow")
                                              Image(systemName: "computermouse").imageScale(.small)
                                          },
                                          selected: session.preferences.mouseBarFollowsPointer) {
                        releaseMouse()
                        session.editSessionPreferences { $0.mouseBarFollowsPointer.toggle() }
                    }
                    FloatingControlButton(title: NSLocalizedString("翻转滚轮", comment: ""),
                                          icon: HStack(spacing: 1) {
                                              Image(systemName: "computermouse")
                                              Image(systemName: "arrow.up.and.down").imageScale(.small)
                                          },
                                          selected: session.preferences.invertWheel) {
                        session.editSessionPreferences { $0.invertWheel.toggle() }
                    }
                    FloatingControlButton(title: NSLocalizedString("快捷键面板", comment: ""),
                                          symbol: "rectangle.grid.2x2",
                                          action: showShortcuts)
                        .disabled(!session.isConnected || session.viewOnly)
                        .opacity(!session.isConnected || session.viewOnly ? 0.45 : 1)
                    if session.remotePlatform != .unknown {
                        FloatingControlButton(title: NSLocalizedString("按键映射", comment: ""),
                                              symbol: "keyboard", selected: !session.keyboardProfile.isEmpty) {
                            activeMappingSheet = .keyboard
                        }
                    }
                    if !session.viewOnly {
                        FloatingControlButton(title: gameActive ? NSLocalizedString("退出游戏模式", comment: "") : NSLocalizedString("游戏模式", comment: ""),
                                              symbol: "gamecontroller", selected: gameActive, action: toggleGame)
                    }
                    if gameActive {
                        FloatingControlButton(title: NSLocalizedString("编辑游戏按键", comment: ""),
                                              symbol: "gearshape", action: editGameControls)
                    }
                }
            }
        }
    }

    private var sessionGroup: some View {
        menuGroup(NSLocalizedString("会话", comment: "")) {
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 3), spacing: 6) {
                if !session.viewOnly {
                    FloatingControlButton(title: NSLocalizedString("剪贴板", comment: ""),
                                          symbol: "doc.on.clipboard",
                                          action: { page = .clipboard })
                    FloatingControlButton(title: NSLocalizedString("直接粘贴", comment: ""),
                                          symbol: "doc.on.clipboard.fill",
                                          action: {
                                              pasteClipboard()
                                              close()
                                          })
                        .disabled(!session.isConnected)
                        .opacity(session.isConnected ? 1 : 0.45)
                    FloatingControlButton(title: NSLocalizedString("文件传输", comment: ""),
                                          symbol: "folder", action: { page = .files })
                    FloatingControlButton(title: NSLocalizedString("远端文件", comment: ""),
                                          symbol: "desktopcomputer", action: {
                                              session.remoteFiles.open(session.remoteFiles.path)
                                              page = .browser
                                          })
                        .disabled(!session.isConnected)
                        .opacity(session.isConnected ? 1 : 0.45)
                }
                FloatingControlButton(title: NSLocalizedString("锁定屏幕", comment: ""),
                                      symbol: "lock",
                                      action: session.lockRemoteScreen)
                    .disabled(!session.isConnected || session.viewOnly)
                    .opacity(!session.isConnected || session.viewOnly ? 0.45 : 1)
                if session.remotePlatform == .windows {
                    FloatingControlButton(title: NSLocalizedString("Ctrl+Alt+Del", comment: ""),
                                          symbol: "exclamationmark.shield",
                                          action: session.sendSecureAttention)
                        .disabled(!session.isConnected || session.viewOnly)
                        .opacity(!session.isConnected || session.viewOnly ? 0.45 : 1)
                }
                FloatingControlButton(
                    title: session.preferences.audioEnabled ? NSLocalizedString("声音", comment: "") : NSLocalizedString("静音", comment: ""),
                    symbol: session.preferences.audioEnabled ? "speaker.wave.2" : "speaker.slash",
                    selected: session.preferences.audioEnabled,
                    action: session.toggleAudio
                )
                if !session.viewOnly && session.supportsMicrophone {
                    FloatingControlButton(
                        title: NSLocalizedString(session.microphoneSharing ? "停止共享麦克风" :
                            session.microphoneRequest != 0 ? "连接中…" : "共享麦克风", comment: ""),
                        symbol: "mic", selected: session.microphoneSharing, action: session.toggleMicrophone)
                }
                if !session.viewOnly && session.privacyScreen.desktopAvailable {
                    FloatingControlButton(
                        title: session.privacyScreen.buttonTitle(at: session.privacyClock),
                        symbol: session.privacyScreen.enabled(at: session.privacyClock) ? "eye.slash" : "eye",
                        selected: session.privacyScreen.enabled(at: session.privacyClock),
                        action: session.togglePrivacyScreen
                    )
                    .disabled(!session.isConnected || !session.privacyScreen.canToggle(at: session.privacyClock))
                    .opacity(session.isConnected && session.privacyScreen.canToggle(at: session.privacyClock) ? 1 : 0.45)
                    .accessibilityLabel(NSLocalizedString("隐私屏", comment: ""))
                    .accessibilityValue(session.privacyScreen.status(at: session.privacyClock))
                    .accessibilityHint(session.privacyScreen.active ? NSLocalizedString("关闭隐私屏", comment: "") : NSLocalizedString("开启隐私屏", comment: ""))
                }
                FloatingControlButton(title: NSLocalizedString("网络状态", comment: ""), symbol: "chart.bar.xaxis") {
                    endpointsExpanded = false
                    page = .networkStats
                }
            }
        }
    }

    // MARK: - 剪贴板页

    @ViewBuilder private var clipboardContent: some View {
        VStack(alignment: .leading, spacing: 8) {
            Toggle(NSLocalizedString("双向自动同步文本剪贴板", comment: ""),
                   isOn: Binding(get: { session.clipboardSyncEnabled }, set: session.setClipboardSync))
                .font(.subheadline)
                .foregroundStyle(FloatingGlass.textPrimary)
                .tint(FloatingGlass.accent)
            Text(NSLocalizedString("默认关闭。开启后返回前台会发送新复制的文本，远端复制的文本会覆盖本机剪贴板。", comment: ""))
                .font(.caption).foregroundStyle(FloatingGlass.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            HStack(alignment: .bottom, spacing: 6) {
                TextField(NSLocalizedString("要发送到远端的文本", comment: ""), text: $clipboardDraft, axis: .vertical)
                    .lineLimit(2...4)
                    .textFieldStyle(.plain)
                    .focused($clipboardFocused)
                    .foregroundStyle(FloatingGlass.textPrimary)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 8)
                    .background(FloatingGlass.inputFill, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.8)
                    }
                    .toolbar {
                        ToolbarItemGroup(placement: .keyboard) {
                            Spacer()
                            Button(NSLocalizedString("完成", comment: "")) {
                                clipboardFocused = false
                            }
                        }
                    }
                if clipboardFocused {
                    Button {
                        clipboardFocused = false
                    } label: {
                        Image(systemName: "keyboard.chevron.compact.down")
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundStyle(FloatingGlass.textPrimary)
                            .frame(width: 36, height: 36)
                            .background(FloatingGlass.controlFill, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                            .overlay {
                                RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    .strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.8)
                            }
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(NSLocalizedString("收起键盘", comment: ""))
                }
            }
            Button {
                if let text = session.localClipboardText(), !text.isEmpty {
                    clipboardDraft = text
                }
                pasteClipboard()
            } label: {
                Label(NSLocalizedString("同步并粘贴", comment: ""), systemImage: "doc.on.clipboard.fill")
            }
            .buttonStyle(FloatingGlassButtonStyle(prominent: true))
            LazyVGrid(columns: [GridItem(.flexible(), spacing: 6), GridItem(.flexible(), spacing: 6)], spacing: 6) {
                Button(NSLocalizedString("Shift+Ins 终端粘贴", comment: "")) { terminalPaste() }
                Button(NSLocalizedString("从本机读取", comment: "")) {
                    if let text = session.localClipboardText() { clipboardDraft = text }
                }
                Button(NSLocalizedString("仅发送文本", comment: "")) { session.sendClipboard(clipboardDraft) }
                Button(NSLocalizedString("复制到本机", comment: ""), action: session.copyReceivedClipboard)
                    .disabled(session.receivedClipboard.isEmpty)
            }
            .buttonStyle(FloatingGlassButtonStyle())
            Text(session.clipboardStatus).font(.caption).foregroundStyle(FloatingGlass.textSecondary)
        }
        .disabled(!session.isConnected || session.viewOnly)
    }

    /// 终端粘贴：等待文本送入远端剪贴板确认后再延迟发送 Shift+Ins，避免跨流乱序粘贴旧内容。
    private func terminalPaste() {
        let text = clipboardDraft.isEmpty ? (session.localClipboardText() ?? "") : clipboardDraft
        guard !text.isEmpty else {
            session.sendKeyChord(45, modifiers: [16])
            return
        }
        clipboardDraft = text
        session.sendClipboard(text) { success in
            guard success, session.isConnected, !session.viewOnly else { return }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) {
                guard session.isConnected, !session.viewOnly else { return }
                session.sendKeyChord(45, modifiers: [16])
            }
        }
    }

    @ViewBuilder private var filesContent: some View {
        if session.isConnected && !session.viewOnly {
            HStack(spacing: 10) {
                FileAction(title: NSLocalizedString("发送文件", comment: ""), icon: "square.and.arrow.up",
                           tint: FloatingGlass.accent, action: chooseFile)
                FileAction(title: NSLocalizedString("远端文件", comment: ""), icon: "desktopcomputer",
                           tint: FloatingGlass.textPrimary, neutral: true) {
                    session.remoteFiles.open(session.remoteFiles.path)
                    page = .browser
                }
            }
            .padding(.bottom, 8)
        }
        TransferList(transfers: session.transfers, canSend: session.isConnected && !session.viewOnly)
    }

    private var disconnectButton: some View {
        VStack(spacing: 0) {
            FloatingGlassDivider()
            Button(role: .destructive, action: disconnect) {
                Text(NSLocalizedString("断开连接", comment: ""))
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(FloatingGlass.error)
                    .frame(maxWidth: .infinity)
                    .frame(height: 38)
                    .background(FloatingGlass.destructiveSoft,
                                in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            }
            .buttonStyle(.plain)
            .padding(.horizontal, 12)
            .padding(.top, 10)
            .padding(.bottom, 12)
        }
    }
}

private extension SessionTransfers.Item {
    var prefix: String {
        let direction = sending ? NSLocalizedString("发送", comment: "") : NSLocalizedString("接收", comment: "")
        return "#\(id + 1)  \(direction)  ·  "
    }
    var status: String {
        switch state {
        case .queued: return NSLocalizedString("等待发送", comment: "")
        case .sending, .receiving: return "\(Int(progress * 100))%"
        case .completed: return NSLocalizedString("已完成", comment: "")
        case .failed: return NSLocalizedString("失败", comment: "")
        case .saved: return NSLocalizedString("文件已保存", comment: "")
        }
    }
    var caption: String { prefix + status }

    var statusColor: Color {
        switch state {
        case .completed, .saved:
            return FloatingGlass.success
        case .failed: return FloatingGlass.error
        case .sending, .receiving: return FloatingGlass.accent
        case .queued: return FloatingGlass.textSecondary
        }
    }
}

private struct TransferSummary: View {
    @ObservedObject var transfers: SessionTransfers
    let openList: () -> Void

    private var counts: String {
        guard transfers.sendCount > 0 else { return "" }
        var value = NSLocalizedString("已处理 {0}/{1} 项", comment: "")
            .replacingOccurrences(of: "{0}", with: String(transfers.sentCount + transfers.failedCount))
            .replacingOccurrences(of: "{1}", with: String(transfers.sendCount))
        if transfers.failedCount > 0 {
            value += " · " + NSLocalizedString("{0} 项失败", comment: "")
                .replacingOccurrences(of: "{0}", with: String(transfers.failedCount))
        }
        return value
    }

    var body: some View {
        if transfers.importFailed {
            Text(NSLocalizedString("无法读取所选文件，请重试", comment: ""))
                .font(.caption).foregroundStyle(FloatingGlass.error)
        }
        if !transfers.items.isEmpty {
            VStack(alignment: .leading, spacing: 5) {
                Button(action: openList) {
                    HStack {
                        Text(NSLocalizedString("文件传输", comment: "") + " (\(transfers.items.count))")
                        Spacer()
                        Text(counts).foregroundStyle(transfers.failedCount > 0 ? FloatingGlass.error : FloatingGlass.textSecondary)
                        Image(systemName: "chevron.right")
                    }
                    .foregroundStyle(FloatingGlass.textPrimary)
                }
                .buttonStyle(.plain)
                .font(.caption.weight(.semibold))
                ForEach(transfers.latestItems) { item in
                    HStack {
                        Text(item.caption).fixedSize()
                        Text(item.name).lineLimit(1).truncationMode(.middle)
                        Spacer(minLength: 0)
                        if let file = item.receivedURL {
                            ShareLink(item: file).labelStyle(.iconOnly).tint(FloatingGlass.accent)
                        }
                    }
                    .font(.caption2)
                    .foregroundStyle(item.state == .failed ? FloatingGlass.error : FloatingGlass.textSecondary)
                }
            }
        }
    }
}

private struct FileAction: View {
    let title: String
    let icon: String
    let tint: Color
    var neutral: Bool = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                Image(systemName: icon).font(.body)
                Text(title).font(.subheadline.weight(.semibold)).lineLimit(2).minimumScaleFactor(0.75)
            }
            .foregroundStyle(tint)
            .padding(.horizontal, 4)
            .frame(maxWidth: .infinity, minHeight: 50)
            .background(neutral ? FloatingGlass.controlFill : tint.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
            .overlay {
                RoundedRectangle(cornerRadius: 12).strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.8)
            }
        }.buttonStyle(.plain)
    }
}

private struct FileBadge: View {
    static let teal = FloatingGlass.teal
    let name: String
    var directory = false
    var size: CGFloat = 40

    private var appearance: (symbol: String, color: Color) {
        if directory { return ("folder.fill", .orange) }
        switch (name as NSString).pathExtension.lowercased() {
        case "pdf": return ("doc.richtext", .red)
        case "doc", "docx", "txt", "md", "rtf", "odt": return ("doc.text", FloatingGlass.accent)
        case "xls", "xlsx", "csv", "ods": return ("tablecells", .green)
        case "zip", "rar", "7z", "tar", "gz": return ("shippingbox", .orange)
        case "jpg", "jpeg", "png", "gif", "webp", "heic", "svg": return ("photo", Self.teal)
        case "mp4", "mov", "mkv", "avi", "webm": return ("play.rectangle", .purple)
        case "mp3", "wav", "aac", "m4a", "flac": return ("music.note", .pink)
        default: return ("doc", FloatingGlass.textSecondary)
        }
    }

    var body: some View {
        let style = appearance
        Image(systemName: style.symbol)
            .font(.system(size: 18, weight: .medium))
            .foregroundStyle(style.color)
            .frame(width: size, height: size)
            .background(style.color.opacity(0.11), in: RoundedRectangle(cornerRadius: 10))
            .accessibilityHidden(true)
    }
}

private struct RemoteFileList: View {
    @ObservedObject var browser: RemoteFiles
    let showTransfers: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            if browser.state == "unsupported" {
                Text(NSLocalizedString("远端不支持文件浏览，请从电脑发送文件。", comment: ""))
                    .font(.subheadline).foregroundStyle(FloatingGlass.textSecondary)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 14)
            } else {
                VStack(spacing: 8) {
                    HStack {
                        Image(systemName: "desktopcomputer").foregroundStyle(FloatingGlass.textSecondary)
                        Text(browser.path == "@roots" ? NSLocalizedString("磁盘", comment: "") : browser.path)
                            .font(.footnote).lineLimit(1).truncationMode(.middle)
                            .foregroundStyle(FloatingGlass.textPrimary)
                    }
                    .padding(.horizontal, 10)
                    .frame(maxWidth: .infinity, minHeight: 36, alignment: .leading)
                    .background(FloatingGlass.inputFill, in: RoundedRectangle(cornerRadius: 10))
                    HStack(spacing: 4) {
                        navigation(NSLocalizedString("主目录", comment: ""), icon: "house", path: "")
                        navigation(NSLocalizedString("磁盘", comment: ""), icon: "externaldrive", path: "@roots")
                        navigation(NSLocalizedString("上级目录", comment: ""), icon: "arrow.up", path: browser.parent)
                        Button { browser.open(browser.path) } label: {
                            Label(NSLocalizedString("刷新", comment: ""), systemImage: "arrow.clockwise")
                                .labelStyle(.iconOnly).frame(width: 40, height: 40)
                                .foregroundStyle(FloatingGlass.textPrimary)
                        }
                        .buttonStyle(.plain)
                    }
                    .foregroundStyle(FloatingGlass.textPrimary)
                }
                .padding(.horizontal, 12)
                .padding(.top, 10)
                .padding(.bottom, 8)
                FloatingGlassDivider()
                if browser.state == "error" {
                    Button(NSLocalizedString("加载失败，点击重试", comment: ""), action: browser.reload)
                        .buttonStyle(.plain)
                        .foregroundStyle(FloatingGlass.accent)
                        .padding(.horizontal, 12)
                        .padding(.top, 8)
                } else if browser.state == "failed" {
                    Text(NSLocalizedString("下载失败，请重试", comment: "")).foregroundStyle(FloatingGlass.error)
                        .padding(.horizontal, 12)
                        .padding(.top, 8)
                } else if browser.state == "loading" {
                    ProgressView().tint(FloatingGlass.accent)
                        .padding(.top, 8)
                } else if browser.entries.isEmpty {
                    Text(NSLocalizedString("空文件夹", comment: "")).foregroundStyle(FloatingGlass.textSecondary)
                        .padding(.horizontal, 12)
                        .padding(.top, 8)
                }
                ScrollView {
                    LazyVStack(spacing: 0) {
                        ForEach(browser.entries, id: \.name) { item in
                            row(item)
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.top, 6)
                    .padding(.bottom, browser.selected.isEmpty ? 14 : 8)
                }
                .clipped()
                .scrollBounceBasedOnSizeIfAvailable()
                .id(browser.path)
                if !browser.selected.isEmpty {
                    FloatingGlassDivider()
                    downloadBar
                        .padding(.horizontal, 12)
                        .padding(.top, 8)
                        .padding(.bottom, 12)
                }
            }
        }
        .font(.subheadline)
        .foregroundStyle(FloatingGlass.textPrimary)
        .tint(FloatingGlass.accent)
        .disabled(browser.pending)
        .onValueChange(of: browser.queued) { _ in showTransfers() }
        .onDisappear { browser.close() }
    }

    private func navigation(_ title: String, icon: String, path: String) -> some View {
        Button { browser.open(path) } label: {
            HStack(spacing: 4) {
                Image(systemName: icon)
                Text(title).font(.caption.weight(.semibold)).lineLimit(2).minimumScaleFactor(0.8)
            }
            .foregroundStyle(FloatingGlass.textPrimary)
            .padding(.horizontal, 4)
            .frame(maxWidth: .infinity, minHeight: 40)
            .background(FloatingGlass.controlFill, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private var downloadBar: some View {
        let bytes = browser.entries.reduce(Int64(0)) { sum, item in
            guard browser.selected.contains(item.name) else { return sum }
            return sum + min(max(item.size, 0), Int64.max - sum)
        }
        let count = NSLocalizedString("已选 {0} 项", comment: "")
            .replacingOccurrences(of: "{0}", with: String(browser.selected.count))
        return HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(count).font(.subheadline.weight(.semibold))
                    .foregroundStyle(FloatingGlass.textPrimary)
                Text(ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file))
                    .font(.caption).foregroundStyle(FloatingGlass.textSecondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Button(action: browser.download) {
                Label(NSLocalizedString("下载", comment: ""), systemImage: "arrow.down.to.line")
                    .font(.subheadline.weight(.semibold)).foregroundStyle(.white)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .background(FloatingGlass.accent, in: RoundedRectangle(cornerRadius: 12))
            }.buttonStyle(.plain)
        }
    }

    private func row(_ item: RemoteFiles.Entry) -> some View {
        let selected = browser.selected.contains(item.name)
        return Button {
            if item.directory { browser.open(browser.path, folder: item.name) }
            else if selected { browser.selected.remove(item.name) }
            else { browser.selected.insert(item.name) }
        } label: {
            HStack {
                FileBadge(name: item.name, directory: item.directory, size: 34)
                Text(item.name).lineLimit(2).truncationMode(.middle).multilineTextAlignment(.leading)
                    .foregroundStyle(FloatingGlass.textPrimary)
                Spacer(minLength: 4)
                if item.directory {
                    Image(systemName: "chevron.right").foregroundStyle(FloatingGlass.textSecondary)
                } else {
                    Text(ByteCountFormatter.string(fromByteCount: item.size, countStyle: .file))
                        .font(.caption).foregroundStyle(FloatingGlass.textSecondary)
                    Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                        .font(.title3).foregroundStyle(selected ? FloatingGlass.accent : FloatingGlass.textMuted)
                        .accessibilityHidden(true)
                }
            }
            .padding(.horizontal, 7)
            .frame(minHeight: 50).contentShape(Rectangle())
            .background(FloatingGlass.accent.opacity(selected ? 0.14 : 0), in: RoundedRectangle(cornerRadius: 12))
        }
        .buttonStyle(.plain)
        .disabled(!item.directory && !selected && browser.selected.count >= 256)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct TransferList: View {
    @ObservedObject var transfers: SessionTransfers
    let canSend: Bool
    @State private var export: SessionTransfers.Item?

    var body: some View {
        LazyVStack(alignment: .leading, spacing: 0) {
            if transfers.importFailed {
                Text(NSLocalizedString("无法读取所选文件，请重试", comment: ""))
                    .font(.caption).foregroundStyle(FloatingGlass.error)
            }
            if transfers.items.isEmpty {
                VStack(spacing: 10) {
                    Image(systemName: "clock.arrow.circlepath").font(.largeTitle)
                    Text(NSLocalizedString("暂无传输记录", comment: "")).font(.subheadline)
                }
                .foregroundStyle(FloatingGlass.textSecondary)
                .frame(maxWidth: .infinity, minHeight: 160)
            } else {
                HStack {
                    Text(NSLocalizedString("传输记录", comment: "")).font(.subheadline.weight(.semibold))
                        .foregroundStyle(FloatingGlass.textPrimary)
                    Text(String(transfers.items.count)).font(.caption.bold())
                        .foregroundStyle(FloatingGlass.textSecondary)
                        .padding(.horizontal, 7).padding(.vertical, 3)
                        .background(FloatingGlass.badgeFill, in: Capsule())
                }.frame(minHeight: 36)
            }
            ForEach(transfers.items) { item in
                HStack {
                    FileBadge(name: item.name)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(item.name).lineLimit(1).minimumScaleFactor(0.88).truncationMode(.middle)
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(FloatingGlass.textPrimary)
                            .accessibilityLabel(item.name)
                        Text("\(Text(item.prefix).foregroundColor(FloatingGlass.textSecondary))\(Text(item.status).foregroundColor(item.statusColor))")
                            .font(.caption)
                        if item.state == .sending || item.state == .receiving {
                            ProgressView(value: item.progress).tint(FloatingGlass.accent)
                        }
                    }
                    Spacer(minLength: 0)
                    if item.sending && item.state == .failed && canSend {
                        Button(NSLocalizedString("重试", comment: "")) { transfers.retry(item) }
                            .buttonStyle(.plain)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 10)
                            .frame(minHeight: 32)
                            .background(FloatingGlass.destructiveFill, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                    } else if let file = item.receivedURL {
                        Button(NSLocalizedString("保存", comment: "")) { export = item }
                            .buttonStyle(.plain)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(FloatingGlass.textPrimary)
                            .padding(.horizontal, 10)
                            .frame(minHeight: 32)
                            .background(FloatingGlass.controlFill, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                            .overlay {
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.8)
                            }
                        ShareLink(item: file).labelStyle(.iconOnly).tint(FloatingGlass.accent)
                    }
                }.frame(minHeight: 68)
                FloatingGlassDivider().padding(.leading, 48)
            }
        }
        .foregroundStyle(FloatingGlass.textPrimary)
        .sheet(item: $export) { item in
            if let url = item.receivedURL {
                TransferDocumentPicker(mode: .export(url)) { _ in transfers.didExport(item) }
            }
        }
    }
}

private struct TransferDocumentPicker: UIViewControllerRepresentable {
    enum Mode { case open, export(URL) }

    @Environment(\.dismiss) private var dismiss
    let mode: Mode
    let onPick: ([URL]) -> Void

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let picker: TransferDocumentPicker
        init(_ picker: TransferDocumentPicker) { self.picker = picker }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            if !urls.isEmpty { picker.onPick(urls) }
            picker.dismiss()
        }

        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
            picker.dismiss()
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let controller: UIDocumentPickerViewController
        switch mode {
        case .open:
            controller = UIDocumentPickerViewController(forOpeningContentTypes: [.item], asCopy: false)
            controller.allowsMultipleSelection = true
        case .export(let url):
            controller = UIDocumentPickerViewController(forExporting: [url], asCopy: true)
        }
        controller.delegate = context.coordinator
        return controller
    }

    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) {}
}

private struct ScrollingCodecName: View {
    let value: String
    @State private var textWidth: CGFloat = 0
    @State private var startedAt = Date()
    @ScaledMetric(relativeTo: .caption) private var lineHeight = 16.0

    var body: some View {
        GeometryReader { bounds in
            TimelineView(.animation(minimumInterval: 1.0 / 30, paused: textWidth <= bounds.size.width)) { context in
                Text(value)
                    .lineLimit(1)
                    .fixedSize()
                    .background {
                        GeometryReader { text in
                            Color.clear
                                .onAppear { textWidth = text.size.width }
                                .onValueChange(of: text.size.width) { textWidth = $0; startedAt = Date() }
                        }
                    }
                    .offset(x: offset(in: bounds.size.width, at: context.date))
                    .frame(width: bounds.size.width, height: bounds.size.height, alignment: .leading)
                    .clipped()
            }
            .onAppear { startedAt = Date() }
            .onValueChange(of: value) { _ in startedAt = Date() }
            .onValueChange(of: bounds.size.width) { _ in startedAt = Date() }
        }
        .frame(height: lineHeight)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(value)
    }

    private func offset(in width: CGFloat, at time: Date) -> CGFloat {
        let distance = max(0, textWidth - width)
        guard distance > 0 else { return width - textWidth }
        // Pause for one second at each end, then repeat at 30 points/second.
        let phase = max(0, time.timeIntervalSince(startedAt)).truncatingRemainder(dividingBy: Double(distance) / 30 + 2)
        return -min(distance, CGFloat(max(0, phase - 1) * 30))
    }
}

private struct FloatingNetworkStatistics: View {
    let snapshot: RemoteNetworkSnapshot
    let platform: RemoteHostPlatform
    let version: String
    private static let localVersion: String = {
        let v = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "—"
        let b = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? ""
        return b.isEmpty ? v : "\(v) (\(b))"
    }()
    let frameSize: CGSize
    @Binding var endpointsExpanded: Bool

    var body: some View {
        VStack(spacing: 10) {
            group(NSLocalizedString("连接概览", comment: "")) {
                VStack(spacing: 7) {
                    if let report = snapshot.report, report.hasDirectEndpoints {
                        Button {
                            endpointsExpanded.toggle()
                        } label: {
                            HStack(spacing: 4) {
                                Text(NSLocalizedString("连接方式", comment: "")).foregroundStyle(FloatingGlass.textSecondary)
                                Spacer(minLength: 8)
                                Text(snapshot.connectionMode).foregroundStyle(FloatingGlass.textPrimary)
                                Image(systemName: endpointsExpanded ? "chevron.down" : "chevron.right")
                                    .font(.caption2).accessibilityHidden(true)
                                    .foregroundStyle(FloatingGlass.textSecondary)
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        if endpointsExpanded {
                            detail(NSLocalizedString("本端地址", comment: ""), value: report.localEndpoint)
                            detail(NSLocalizedString("对端地址", comment: ""), value: report.remoteEndpoint)
                        }
                    } else {
                        detail(NSLocalizedString("连接方式", comment: ""), value: snapshot.connectionMode)
                    }
                    HStack {
                        Text(NSLocalizedString("媒体加密", comment: ""))
                            .foregroundStyle(FloatingGlass.textSecondary)
                        Spacer(minLength: 8)
                        if let report = snapshot.report {
                            Label(report.srtpActive ? NSLocalizedString("SRTP 已启用", comment: "") : NSLocalizedString("未启用", comment: ""),
                                  systemImage: report.srtpActive ? "lock.shield" : "lock.open")
                                .foregroundStyle(report.srtpActive ? FloatingGlass.success : FloatingGlass.textSecondary)
                        } else {
                            Text("—").foregroundStyle(FloatingGlass.textSecondary)
                        }
                    }
                    .accessibilityElement(children: .combine)
                    codec(NSLocalizedString("控制端", comment: ""), value: "iOS / " + Self.localVersion)
                    codec(NSLocalizedString("被控端", comment: ""), value: hostSystem)
                    codec(NSLocalizedString("采集方式", comment: ""), value: snapshot.captureMethod)
                    codec(NSLocalizedString("被控端编码器", comment: ""), value: snapshot.remoteVideoEncoder)
                    codec(NSLocalizedString("控制端解码器", comment: ""), value: snapshot.localVideoDecoder)
                }
                .font(.caption.monospacedDigit())
                .foregroundStyle(FloatingGlass.textPrimary)
            }

            group(NSLocalizedString("实时流控", comment: "")) {
                VStack(spacing: 7) {
                    detail(NSLocalizedString("帧率", comment: ""), value: "\(snapshot.framesPerSecond) FPS")
                    detail(NSLocalizedString("分辨率", comment: ""), value: resolution)
                    detail(NSLocalizedString("画面延时", comment: ""), value: RemoteNetworkSnapshot.latency(snapshot.videoLatencyMilliseconds))
                    detail(NSLocalizedString("连接延时（RTT）", comment: ""), value: RemoteNetworkSnapshot.latency(snapshot.rttMilliseconds))
                }
                .font(.caption.monospacedDigit())
                .foregroundStyle(FloatingGlass.textPrimary)
            }

            group(NSLocalizedString("流量统计", comment: "")) {
                VStack(spacing: 0) {
                    trafficRow("", inbound: NSLocalizedString("接收", comment: ""), outbound: NSLocalizedString("发送", comment: ""), loss: NSLocalizedString("丢包率", comment: ""))
                        .foregroundStyle(FloatingGlass.textSecondary)
                    trafficRow(NSLocalizedString("视频", comment: ""), statistics: snapshot.report?.video)
                    trafficRow(NSLocalizedString("音频", comment: ""), statistics: snapshot.report?.audio)
                    trafficRow(NSLocalizedString("数据", comment: ""), statistics: snapshot.report?.data)
                    trafficRow(NSLocalizedString("合计", comment: ""), statistics: snapshot.report?.total)
                        .fontWeight(.semibold)
                        .background(FloatingGlass.accent.opacity(0.10), in: RoundedRectangle(cornerRadius: 5))
                }
                .font(.caption.monospacedDigit())
                .foregroundStyle(FloatingGlass.textPrimary)
            }
        }
        .padding(.vertical, 2)
    }

    private func group<Content: View>(_ title: String,
                                      @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title)
                .font(.system(size: 11, weight: .semibold))
                .foregroundStyle(FloatingGlass.textSecondary)
                .padding(.leading, 2)
            content()
                .padding(9)
                .background(FloatingGlass.cardFill, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .strokeBorder(FloatingGlass.cardBorder, lineWidth: 0.8)
                }
        }
    }

    private var hostSystem: String {
        if platform == .unknown && version.isEmpty { return "—" }
        return (platform == .unknown ? "—" : platform.displayName) + " / " + (version.isEmpty ? "—" : version)
    }

    private var resolution: String {
        guard frameSize.width > 0, frameSize.height > 0 else { return "—" }
        return "\(Int(frameSize.width)) × \(Int(frameSize.height))"
    }

    private func detail(_ title: String, value: String) -> some View {
        HStack {
            Text(title).foregroundStyle(FloatingGlass.textSecondary)
            Spacer(minLength: 8)
            Text(value).foregroundStyle(FloatingGlass.textPrimary)
        }
        .accessibilityElement(children: .combine)
    }

    private func codec(_ title: String, value: String) -> some View {
        HStack(spacing: 8) {
            Text(title).foregroundStyle(FloatingGlass.textSecondary).fixedSize()
            ScrollingCodecName(value: value.isEmpty ? "—" : value)
                .foregroundStyle(FloatingGlass.textPrimary)
        }
        .accessibilityElement(children: .combine)
    }

    private func trafficRow(_ title: String, statistics: RemoteTrafficStatistics?) -> some View {
        trafficRow(title,
                   inbound: RemoteNetworkSnapshot.bitrate(statistics?.inboundBitrate),
                   outbound: RemoteNetworkSnapshot.bitrate(statistics?.outboundBitrate),
                   loss: RemoteNetworkSnapshot.lossRate(statistics?.lossRate))
            .accessibilityLabel(String(format: NSLocalizedString("%1$@，接收 %2$@，发送 %3$@，丢包率 %4$@", comment: ""), String(describing: title), String(describing: RemoteNetworkSnapshot.bitrate(statistics?.inboundBitrate)), String(describing: RemoteNetworkSnapshot.bitrate(statistics?.outboundBitrate)), String(describing: RemoteNetworkSnapshot.lossRate(statistics?.lossRate))))
    }

    private func trafficRow(_ title: String, inbound: String,
                            outbound: String, loss: String) -> some View {
        HStack(spacing: 6) {
            Text(title).frame(width: 62, alignment: .leading)
            Text(inbound).frame(maxWidth: .infinity, alignment: .trailing)
            Text(outbound).frame(maxWidth: .infinity, alignment: .trailing)
            Text(loss).frame(width: 54, alignment: .trailing)
        }
        .lineLimit(1)
        .minimumScaleFactor(0.9)
        .padding(.horizontal, 4)
        .padding(.vertical, 5)
        .accessibilityElement(children: .combine)
    }
}

private struct FloatingVideoSettings: View {
    @ObservedObject var session: RemoteSessionModel
    @State private var showingResolutions = false
    @State private var customAlert: CustomField?
    @State private var customInput = ""

    private enum CustomField: Identifiable {
        case frameRate
        case maxBitrate
        var id: Self { self }
    }

    var body: some View {
        let display = session.displayResolutions.display(session.selectedDisplay)
        let canChooseResolution = !session.viewOnly && session.isConnected && !session.displayResolutions.pending
            && !session.privacyScreen.unlockNotice && display?.modes.isEmpty == false
        let maxFps = session.videoSettings.supportsHighFrameRate ? RemoteVideoSettings.maxFrameRate : 60

        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 5) {
                Text(NSLocalizedString("被控端分辨率", comment: ""))
                    .font(.caption).foregroundStyle(FloatingGlass.textSecondary)
                Button {
                    showingResolutions = true
                } label: {
                    HStack {
                        Text(display?.current.label ?? NSLocalizedString("设备不支持", comment: ""))
                            .foregroundStyle(FloatingGlass.textPrimary)
                        Spacer()
                        Image(systemName: "chevron.forward")
                            .foregroundStyle(FloatingGlass.textSecondary)
                            .accessibilityHidden(true)
                    }
                    .font(.subheadline).padding(8)
                    .background(FloatingGlass.inputFill, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.8)
                    }
                }
                .buttonStyle(.plain)
                .disabled(!canChooseResolution)
                if session.displayResolutions.pending {
                    Text(NSLocalizedString("等待电脑端确认…", comment: "")).font(.caption).foregroundStyle(FloatingGlass.textSecondary)
                } else if session.displayResolutions.failed {
                    Text(NSLocalizedString("调整失败，请重试。", comment: "")).font(.caption).foregroundStyle(FloatingGlass.textSecondary)
                }
            }
            settingRow(NSLocalizedString("画面质量", comment: ""), options: [NSLocalizedString("低", comment: ""), NSLocalizedString("中", comment: ""), NSLocalizedString("高", comment: "")],
                       values: [0, 1, 2], selection: Binding(
                        get: { session.videoSettings.selection.quality },
                        set: { session.updateVideoSettings(quality: $0) }
                       ))
            chipSettingRow(
                NSLocalizedString("画面采集帧率", comment: ""),
                values: session.videoSettings.frameRates,
                current: session.videoSettings.selection.frameRate,
                label: { "\($0)" },
                select: { session.updateVideoSettings(frameRate: $0) },
                onCustom: {
                    customInput = String(session.videoSettings.selection.frameRate)
                    customAlert = .frameRate
                }
            )
            chipSettingRow(
                NSLocalizedString("最大码率", comment: ""),
                values: RemoteVideoSettings.maxBitrates,
                current: session.videoSettings.selection.maxBitrateBps,
                label: RemoteVideoSettings.bitrateLabel,
                select: { session.updateVideoSettings(maxBitrateBps: $0) },
                onCustom: {
                    customInput = String(session.videoSettings.selection.maxBitrateBps / 1_000_000)
                    customAlert = .maxBitrate
                }
            )
            settingRow(NSLocalizedString("画面偏好", comment: ""), options: VideoAdaptationPolicy.allCases.map(\.title),
                       values: VideoAdaptationPolicy.allCases.map { $0.bridgeValue.rawValue },
                       selection: Binding(
                        get: { session.videoSettings.selection.preference },
                        set: { session.updateVideoSettings(preference: $0) }
                       ))
        }
        .padding(.vertical, 2)
        .sheet(isPresented: $showingResolutions) {
            if let display {
                DisplayResolutionList(display: display) { mode in
                    session.updateDisplayResolution(mode, displayID: display.display_id, displayKey: display.display_key)
                }
            }
        }
        .alert(
            customAlert == .frameRate
                ? NSLocalizedString("自定义采集帧率 (fps)", comment: "")
                : NSLocalizedString("自定义最大码率 (Mbps)", comment: ""),
            isPresented: Binding(get: { customAlert != nil }, set: { if !$0 { customAlert = nil } })
        ) {
            TextField(customAlert == .frameRate ? "15 - \(maxFps)" : "0 - 100", text: $customInput)
                .keyboardType(.numberPad)
            Button(NSLocalizedString("确定", comment: "")) {
                let raw = customInput.trimmingCharacters(in: .whitespacesAndNewlines)
                if let val = Int(raw) {
                    if customAlert == .frameRate, (RemoteVideoSettings.minFrameRate...maxFps).contains(val) {
                        session.updateVideoSettings(frameRate: val)
                    } else if customAlert == .maxBitrate, (0...100).contains(val) {
                        session.updateVideoSettings(maxBitrateBps: val * 1_000_000)
                    }
                }
                customAlert = nil
            }
            Button(NSLocalizedString("取消", comment: ""), role: .cancel) { customAlert = nil }
        }
        .onValueChange(of: canChooseResolution ? display?.display_key : nil) { _ in
            showingResolutions = false
        }
    }

    private func chipSettingRow(_ title: String,
                                values: [Int],
                                current: Int,
                                label: @escaping (Int) -> String,
                                select: @escaping (Int) -> Void,
                                onCustom: @escaping () -> Void) -> some View {
        let showSelection = session.videoSettings.pending || session.videoSettings.hasConfirmation
        let isCustom = showSelection && !values.contains(current)
        return VStack(alignment: .leading, spacing: 5) {
            HStack {
                Text(title)
                    .font(.caption)
                    .foregroundStyle(FloatingGlass.textSecondary)
                Spacer()
                Button {
                    onCustom()
                } label: {
                    Text(isCustom ? "\(NSLocalizedString("自定义", comment: "")) (\(label(current)))" : NSLocalizedString("自定义", comment: ""))
                        .font(.caption2.weight(.medium))
                        .foregroundStyle(isCustom ? Color.white : FloatingGlass.accent)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(isCustom ? FloatingGlass.accent : FloatingGlass.controlFill,
                                    in: Capsule())
                }
                .buttonStyle(.plain)
                .disabled(!session.canChangeVideoSettings)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(values, id: \.self) { value in
                        let selected = showSelection && current == value
                        Button {
                            select(value)
                        } label: {
                            Text(label(value))
                                .font(.caption.weight(selected ? .semibold : .regular))
                                .foregroundStyle(selected ? Color.white : FloatingGlass.textPrimary)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 6)
                                .background(selected ? FloatingGlass.accent : FloatingGlass.controlFill,
                                            in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                        }
                        .buttonStyle(.plain)
                        .disabled(!session.canChangeVideoSettings)
                    }
                }
            }
            .clipped()
        }
    }

    private func settingRow(_ title: String, options: [String], values: [Int],
                            selection: Binding<Int>) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(title)
                .font(.caption)
                .foregroundStyle(FloatingGlass.textSecondary)
            let showSelection = session.videoSettings.pending || session.videoSettings.hasConfirmation
            SettingsSegments(labels: options, selectedIndex: showSelection ? values.firstIndex(of: selection.wrappedValue) : nil,
                             forcedDark: true) {
                selection.wrappedValue = values[$0]
            }
            .disabled(!session.canChangeVideoSettings)
        }
    }
}

private struct DisplayResolutionList: View {
    let display: RemoteDisplayResolutionInfo
    let select: (RemoteDisplayResolution) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let modes = Set(display.modes).sorted { ($0.width, $0.height) > ($1.width, $1.height) }
        NavigationStack {
            List(modes, id: \.self) { mode in
                Button {
                    select(mode)
                    dismiss()
                } label: {
                    HStack {
                        Text(mode.label).foregroundStyle(.primary)
                        Spacer()
                        if mode == display.current {
                            Image(systemName: "checkmark").accessibilityHidden(true)
                        }
                    }
                }
                .accessibilityAddTraits(mode == display.current ? .isSelected : [])
                .listRowBackground(MobileTheme.surface)
            }
            .mobileListBackground()
            .navigationTitle(NSLocalizedString("被控端分辨率", comment: ""))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(NSLocalizedString("取消", comment: "")) { dismiss() }
                }
            }
        }
    }
}

private struct FixedPointerIcon: View {
    let locked: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private let outline = StrokeStyle(lineWidth: 1.4, lineCap: .round, lineJoin: .round)

    var body: some View {
        HStack(alignment: .bottom, spacing: 1) {
            RemoteCursorArrowShape()
                .stroke(style: outline)
                .frame(width: 14, height: 17)
            VStack(spacing: 0) {
                Path { shackle in
                    shackle.move(to: CGPoint(x: 2.25, y: 10))
                    shackle.addLine(to: CGPoint(x: 2.25, y: 7))
                    shackle.addArc(center: CGPoint(x: 5, y: 7), radius: 2.75,
                                   startAngle: .degrees(180), endAngle: .degrees(360), clockwise: false)
                    shackle.addLine(to: CGPoint(x: 7.75, y: 10))
                }
                .stroke(style: outline)
                .frame(width: 10, height: 10)
                .clipped()
                .rotation3DEffect(.degrees(locked ? 0 : 180), axis: (x: 0, y: 1, z: 0),
                                  anchor: UnitPoint(x: 0.775, y: 1), perspective: 0)
                .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: locked)
                RoundedRectangle(cornerRadius: 1.7)
                    .strokeBorder(style: outline)
                    .frame(width: 10, height: 7)
            }
        }
        .padding(.trailing, 4) // Reserve the open shackle's width in both states.
        .environment(\.layoutDirection, .leftToRight)
    }
}

private struct FloatingControlButton<Icon: View>: View {
    let title: String
    let icon: Icon
    var selected = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            FloatingControlLabel(title: title, icon: icon, selected: selected)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private extension FloatingControlButton where Icon == Image {
    init(title: String, symbol: String, selected: Bool = false, action: @escaping () -> Void) {
        self.init(title: title, icon: Image(systemName: symbol), selected: selected, action: action)
    }
}

private struct FloatingControlLabel<Icon: View>: View {
    let title: String
    let icon: Icon
    var selected = false

    var body: some View {
        VStack(spacing: 4) {
            icon
                .font(.system(size: 16, weight: .semibold))
                .accessibilityHidden(true)
            Text(title)
                .font(.system(size: 11, weight: .medium))
                .lineLimit(2)
                .multilineTextAlignment(.center)
                .minimumScaleFactor(0.78)
        }
        .foregroundStyle(selected ? FloatingGlass.accent : FloatingGlass.textPrimary)
        .padding(.horizontal, 5)
        .padding(.vertical, 6)
        .frame(maxWidth: .infinity, minHeight: 56)
        .background(selected ? FloatingGlass.accent.opacity(0.18) : FloatingGlass.controlFill,
                    in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .strokeBorder(selected ? FloatingGlass.selectedBorder : FloatingGlass.controlBorder, lineWidth: 0.8)
        }
    }
}

private struct RemoteCursorOverlay: View {
    let normalizedPosition: CGPoint
    let normalizedVisualOffset: CGPoint
    let contentSize: CGSize
    let viewportScale: CGFloat
    let bitmap: RemoteCursorBitmap?
    let shape: Int

    var body: some View {
        let scale = max(viewportScale, 0.0001)
        // The bitmap carries its own hotspot. The visual offset corrects only
        // the locally drawn semantic glyph.
        let visualOffset = bitmap == nil ? normalizedVisualOffset : .zero
        let x = min(max(normalizedPosition.x + visualOffset.x, 0), 1) *
            contentSize.width
        let y = min(max(normalizedPosition.y + visualOffset.y, 0), 1) *
            contentSize.height
        let offset = bitmap.map {
            CGPoint(x: $0.image.size.width / 2 - $0.hotspot.x, y: $0.image.size.height / 2 - $0.hotspot.y)
        } ?? RemoteCursorGlyph.hotspotOffset(for: shape)

        ZStack(alignment: .topLeading) {
            Group {
                if let bitmap {
                    bitmap
                } else {
                    RemoteCursorGlyph(shape: shape)
                }
            }
                // The cursor lives inside the exact same transformed view as
                // the decoded frame, so its anchor cannot drift from video
                // because of an independently reconstructed transform. Undo
                // the outer zoom for the glyph itself and pre-divide the
                // hotspot offset so the cursor remains a constant screen size.
                .scaleEffect(1 / scale, anchor: .center)
                .position(x: x + offset.x / scale,
                          y: y + offset.y / scale)
        }
        .frame(width: contentSize.width, height: contentSize.height,
               alignment: .topLeading)
    }
}

extension RemoteCursorBitmap: View {
    var body: some View {
        // Keep the cursor's fractional display scale in the layout. Passing
        // the UIImage to SwiftUI also registers that scale with UIImageAsset.
        if let pixels = image.cgImage {
            Image(decorative: pixels, scale: 1)
                .interpolation(.high)
                .resizable()
                .frame(width: image.size.width, height: image.size.height)
                .accessibilityHidden(true)
        }
    }
}

struct RemoteCursorGlyph: View {
    static let side: CGFloat = 15
    private static let glyphWidth = side * 5 / 6
    let shape: Int

    var body: some View {
        Group {
            if shape == 0 {
                ZStack {
                    RemoteCursorArrowShape()
                        .stroke(Color.black, style: StrokeStyle(lineWidth: Self.side / 10, lineJoin: .round))
                    RemoteCursorArrowShape()
                        .fill(Color.white)
                }
                .frame(width: Self.glyphWidth, height: Self.side)
            } else if shape == 7 {
                ZStack {
                    RemoteIBeamShape()
                        .stroke(Color.black, lineWidth: Self.side / 10)
                    RemoteIBeamShape()
                        .stroke(Color.white, lineWidth: Self.side / 20)
                }
                .frame(width: Self.glyphWidth, height: Self.side)
            } else {
                Image(systemName: availableSymbolName)
                    .font(.system(size: Self.glyphWidth, weight: .black))
                    .symbolRenderingMode(.monochrome)
                    .foregroundStyle(.white)
                    .shadow(color: .black, radius: 0.75)
            }
        }
        .frame(width: Self.side, height: Self.side)
        .accessibilityHidden(true)
    }

    static func hotspotOffset(for shape: Int) -> CGPoint {
        switch shape {
        case 0:
            // Tip of the centered arrow path.
            return CGPoint(x: glyphWidth * (0.5 - 0.08), y: side * (0.5 - 0.04))
        case 3:
            return CGPoint(x: side * 0.3, y: side * 0.3)
        default:
            return .zero
        }
    }

    private var availableSymbolName: String {
        let desired: String
        switch shape {
        case 2: desired = "questionmark.circle.fill"
        case 3: desired = "hand.point.up.left.fill"
        case 4: desired = "arrow.triangle.2.circlepath"
        case 5: desired = "hourglass"
        case 6: desired = "scope"
        case 8: desired = "arrow.turn.up.right"
        case 9: desired = "plus.square.on.square"
        case 10: desired = "arrow.up.and.down.and.arrow.left.and.right"
        case 11, 12: desired = "nosign"
        case 13: desired = "hand.raised.fill"
        case 14: desired = "hand.raised.fist.fill"
        case 15, 25: desired = "arrow.left.and.right"
        case 16, 26: desired = "arrow.up.and.down"
        case 17: desired = "arrow.up"
        case 18: desired = "arrow.right"
        case 19: desired = "arrow.down"
        case 20: desired = "arrow.left"
        case 21: desired = "arrow.up.right"
        case 22: desired = "arrow.up.left"
        case 23: desired = "arrow.down.right"
        case 24: desired = "arrow.down.left"
        case 27: desired = "arrow.up.right.and.arrow.down.left"
        case 28: desired = "arrow.up.left.and.arrow.down.right"
        default: desired = "arrow.up.left"
        }
        return UIImage(systemName: desired) == nil ? "arrow.up.left" : desired
    }
}

struct RemoteCursorArrowShape: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: rect.minX + rect.width * 0.08,
                              y: rect.minY + rect.height * 0.04))
        path.addLine(to: CGPoint(x: rect.minX + rect.width * 0.08,
                                 y: rect.minY + rect.height * 0.78))
        path.addLine(to: CGPoint(x: rect.minX + rect.width * 0.34,
                                 y: rect.minY + rect.height * 0.60))
        path.addLine(to: CGPoint(x: rect.minX + rect.width * 0.55,
                                 y: rect.minY + rect.height * 0.94))
        path.addLine(to: CGPoint(x: rect.minX + rect.width * 0.73,
                                 y: rect.minY + rect.height * 0.84))
        path.addLine(to: CGPoint(x: rect.minX + rect.width * 0.52,
                                 y: rect.minY + rect.height * 0.51))
        path.addLine(to: CGPoint(x: rect.minX + rect.width * 0.88,
                                 y: rect.minY + rect.height * 0.49))
        path.closeSubpath()
        return path
    }
}

private struct RemoteIBeamShape: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        let centerX = rect.midX
        let top = rect.minY + 2
        let bottom = rect.maxY - 2
        path.move(to: CGPoint(x: centerX, y: top))
        path.addLine(to: CGPoint(x: centerX, y: bottom))
        path.move(to: CGPoint(x: rect.minX + 5, y: top))
        path.addLine(to: CGPoint(x: rect.maxX - 5, y: top))
        path.move(to: CGPoint(x: rect.minX + 5, y: bottom))
        path.addLine(to: CGPoint(x: rect.maxX - 5, y: bottom))
        return path
    }
}

private struct KeyboardMappingSheet: View {
    @ObservedObject var session: RemoteSessionModel
    @Environment(\.dismiss) private var dismiss
    @State private var draft: HardwareKeyMapping?
    @State private var device = false
    @State private var reset = false
    @State private var error = false
    private var mac: Bool { session.remotePlatform == .macos }

    private func load(restore: Bool = false) {
        let defaults = UserDefaults.standard
        let platform = defaults.string(forKey: session.keyboardMappingKey(device: false)) ?? ""
        let existing = defaults.string(forKey: session.keyboardMappingKey(device: true))
        device = existing != nil
        reset = device && restore
        let profile = restore ? (device ? platform : "@plain") : (existing ?? platform)
        draft = HardwareKeyMapping.load(profile, mac: mac, swap: session.swapCtrlAndCommand)
        error = draft == nil
    }

    private func change(_ op: String, _ index: Int, row: Int = -1) {
        if op == "preset" && index == 3 {
            draft?.preset = index
            return
        }
        guard let current = draft, let next = HardwareKeyMapping.load(
            current.profile, mac: mac, swap: session.swapCtrlAndCommand,
            op: op, index: index, row: row
        ) else {
            error = true
            return
        }
        draft = next
        reset = false
        error = false
    }

    private func save() {
        guard let value = draft else { return }
        let key = session.keyboardMappingKey(device: device)
        if reset { UserDefaults.standard.removeObject(forKey: key) }
        else { UserDefaults.standard.set(value.profile, forKey: key) }
        session.reloadKeyboardMapping()
        dismiss()
    }

    var body: some View {
        NavigationStack {
            Form {
                if let value = draft {
                    if !mac {
                        Section {
                            Picker("映射方案", selection: Binding(get: { value.preset }, set: { change("preset", $0) })) {
                                Text("原始按键").tag(0)
                                Text("快捷键习惯").tag(1)
                                Text("物理位置").tag(2)
                                Text("自定义").tag(3)
                            }
                        }
                        .listRowBackground(MobileTheme.surface)
                    }
                    Section {
                        ForEach(value.sources.indices, id: \.self) { row in
                            Picker(selection: Binding(get: { value.selected[row] },
                                                      set: { change("key", $0, row: row) })) {
                                ForEach(value.targets.indices, id: \.self) { n in
                                    Text(verbatim: value.targets[n]).tag(n)
                                }
                                if value.selected[row] == 3 { Text("自定义").tag(3) }
                            } label: { Text(verbatim: value.sources[row]) }
                        }
                    } header: {
                        HStack {
                            Text("本地按键")
                            Spacer()
                            Text("远端按键")
                        }
                    }
                    .listRowBackground(MobileTheme.surface)
                }
                Section("跨设备同步（经被控电脑中转）") {
                    Button("上传按键方案到电脑中转") {
                        Task { @MainActor in session.uploadKeymapToRemoteHost() }
                    }
                    .disabled(!session.isConnected || session.viewOnly)
                    Button("从电脑拉取按键方案") {
                        Task { @MainActor in session.fetchKeymapFromRemoteHost() }
                    }
                    .disabled(!session.isConnected)
                }
                .listRowBackground(MobileTheme.surface)
                Section {
                    Button("恢复默认") { load(restore: true) }
                    if error { Text("保存失败，请重试").foregroundColor(.red) }
                } footer: {
                    if device && !reset { Text("仅此设备") }
                    else { Text("部分快捷键可能只在本机生效，远端不会响应。") }
                }
                .listRowBackground(MobileTheme.surface)
            }
            .mobileListBackground()
            .navigationTitle("按键映射")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("保存") { save() }.disabled(draft == nil || error) }
            }
        }
        .onAppear { if draft == nil { load() } }
        .onValueChange(of: session.keyboardProfile) { _ in load() }
        .safeAreaInset(edge: .bottom) { KeymapNotice(message: session.floatingToastMessage) }
    }
}
