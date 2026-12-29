import SwiftUI
import UIKit

// MARK: - UIKit 多指独立触控悬浮键位层

/// 单个悬浮控件：独立跟踪自己的 UITouch，互不抢占，实现按住组合键同时用另一根手指划屏/拖鼠标。
final class FloatingWidgetView: UIView {
    private(set) var widget: FloatingKeymapWidget
    var platform: String = "windows"
    var onRawKey: ((Int, Bool) -> Void)?
    var onMouseButton: ((RemoteMouseInput.Button, Bool) -> Void)?
    var onMouseDrag: ((CGSize) -> Void)?
    var onScrollStep: ((Int) -> Void)?
    var onTapAction: (() -> Void)?
    var onOpenClipboard: (() -> Void)?

    private let label = UILabel()
    private let wheelView = WheelTrackView()
    private var pressed = false
    private var pressedKeys: [Int] = []
    private var heldButton: RemoteMouseInput.Button?

    private var activeTouch: UITouch?
    // Only binding changes cancel a press. Presentation edits can keep it alive.
    private struct InputSignature: Equatable {
        let id: String
        let type: String
        let key: Int
        let modifiers: [Int]

        init(_ widget: FloatingKeymapWidget) {
            id = widget.id
            type = widget.type
            key = widget.key
            modifiers = widget.modifiers
        }
    }
    private var downSignature: InputSignature?
    private var bindingCancelled = false
    private var downPoint = CGPoint.zero
    private var lastPoint = CGPoint.zero
    private var maxTravel: CGFloat = 0
    private var dragUnlocked = false
    private var wheelRemainder: CGFloat = 0
    private var wheelScrolled = false
    private var longPressWork: DispatchWorkItem?
    private var longPressFired = false
    private static let clipboardLongPressDelay: TimeInterval = 0.45
    private static let tapMoveThreshold: CGFloat = 18

    init(widget: FloatingKeymapWidget) {
        self.widget = widget
        super.init(frame: .zero)
        isMultipleTouchEnabled = false
        isOpaque = false
        backgroundColor = .clear
        label.textAlignment = .center
        label.textColor = UIColor(red: 0xED / 255, green: 0xED / 255, blue: 0xEF / 255, alpha: 1)
        label.font = UIFont.systemFont(ofSize: 12, weight: .semibold)
        label.numberOfLines = 2
        label.adjustsFontSizeToFitWidth = true
        label.minimumScaleFactor = 0.58
        label.isUserInteractionEnabled = false
        addSubview(label)
        wheelView.isUserInteractionEnabled = false
        addSubview(wheelView)
        applyAppearance()
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    func update(widget: FloatingKeymapWidget, platform: String, width: CGFloat) {
        if pressed && downSignature != InputSignature(widget) {
            bindingCancelled = true
            releaseInput()
        }
        self.widget = widget
        self.platform = platform
        applyAppearance()
        let maxSize = max(9, min(13, floor(width * 0.28)))
        label.font = UIFont.systemFont(ofSize: maxSize, weight: .semibold)
    }

    private func applyAppearance() {
        let isWheel = widget.widgetType == .SCROLL_WHEEL
        label.isHidden = isWheel
        wheelView.isHidden = !isWheel
        label.text = widget.displayLabel(platform: platform)
        applyHighlight(pressed)
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        layer.cornerRadius = min(bounds.width, bounds.height) / 2
        label.frame = bounds.insetBy(dx: 3, dy: 2)
        wheelView.frame = bounds
        wheelView.setNeedsDisplay()
    }

    private func applyHighlight(_ highlighted: Bool) {
        pressed = highlighted
        let accent = UIColor(red: 0x0A / 255, green: 0x84 / 255, blue: 1.0, alpha: 1)
        let base = UIColor(red: 0x14 / 255, green: 0x14 / 255, blue: 0x1A / 255, alpha: 1)
        let alpha = min(max(widget.opacity, 0.20), 1.0)
        backgroundColor = (highlighted ? accent : base).withAlphaComponent(highlighted ? max(alpha, 0.85) : alpha)
        layer.borderWidth = 0.9
        layer.borderColor = (highlighted ? UIColor(white: 1, alpha: 0.5) : UIColor(white: 1, alpha: 0.18)).cgColor
        layer.shadowColor = UIColor.black.cgColor
        layer.shadowOpacity = 0.28
        layer.shadowRadius = 6
        layer.shadowOffset = CGSize(width: 0, height: 2)
        // Keep the touch coordinate system stable while animating the contents.
        UIView.animate(withDuration: 0.12) {
            let transform = highlighted ? CGAffineTransform(scaleX: 0.95, y: 0.95) : .identity
            self.label.transform = transform
            self.wheelView.transform = transform
        }
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard activeTouch == nil, let touch = touches.first else { return }
        activeTouch = touch
        downSignature = InputSignature(widget)
        bindingCancelled = false
        downPoint = touch.location(in: self)
        lastPoint = downPoint
        maxTravel = 0
        dragUnlocked = false
        wheelRemainder = 0
        wheelScrolled = false
        longPressFired = false
        cancelLongPress()
        if widget.widgetType == .ACTION_CLIPBOARD {
            let work = DispatchWorkItem { [weak self] in
                guard let self, self.window != nil, !self.isHidden,
                      self.activeTouch != nil, !self.bindingCancelled,
                      !self.dragUnlocked, !self.longPressFired else { return }
                self.longPressFired = true
                UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                self.onOpenClipboard?()
            }
            longPressWork = work
            DispatchQueue.main.asyncAfter(deadline: .now() + Self.clipboardLongPressDelay, execute: work)
        }
        UIDevice.current.playInputClick()
        applyHighlight(true)

        switch widget.widgetType {
        case .SINGLE_KEY, .COMBO_KEY:
            let seq = widget.keySequence
            pressedKeys = seq
            for code in seq { onRawKey?(code, true) }
        case .MOUSE_LEFT, .MOUSE_RIGHT, .MOUSE_MIDDLE:
            let btn: RemoteMouseInput.Button = widget.widgetType == .MOUSE_LEFT ? .left :
                (widget.widgetType == .MOUSE_RIGHT ? .right : .middle)
            heldButton = btn
            onMouseButton?(btn, true)
        default:
            break
        }
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let activeTouch, touches.contains(activeTouch) else { return }
        let current = activeTouch.location(in: self)
        let travel = hypot(current.x - downPoint.x, current.y - downPoint.y)
        maxTravel = max(maxTravel, travel)
        if travel > Self.tapMoveThreshold { cancelLongPress() }
        switch widget.widgetType {
        case .MOUSE_LEFT, .MOUSE_RIGHT, .MOUSE_MIDDLE:
            guard dragUnlocked || travel >= 8 else { return }
            let origin = dragUnlocked ? lastPoint : downPoint
            dragUnlocked = true
            onMouseDrag?(CGSize(width: current.x - origin.x, height: current.y - origin.y))
            lastPoint = current
        case .SCROLL_WHEEL:
            let dy = current.y - lastPoint.y
            lastPoint = current
            if abs(current.y - downPoint.y) > 6 { wheelScrolled = true }
            wheelRemainder += dy
            let step: CGFloat = 18
            while wheelRemainder >= step {
                wheelRemainder -= step
                wheelScrolled = true
                wheelView.advance(6)
                onScrollStep?(-1) // 手指下滑 -> 标准滚轮向下
            }
            while wheelRemainder <= -step {
                wheelRemainder += step
                wheelScrolled = true
                wheelView.advance(-6)
                onScrollStep?(1) // 手指上推 -> 标准滚轮向上
            }
        default:
            break
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let activeTouch, touches.contains(activeTouch) else { return }
        let endPoint = activeTouch.location(in: self)
        let travel = max(maxTravel, hypot(endPoint.x - downPoint.x, endPoint.y - downPoint.y))
        let inBounds = bounds.insetBy(dx: -8, dy: -8).contains(endPoint)
        let wasLongPress = longPressFired
        cancelLongPress()
        let canTap = !wasLongPress && !bindingCancelled && downSignature == InputSignature(widget) && inBounds && travel <= Self.tapMoveThreshold
        releaseInput()
        guard canTap else { return }
        switch widget.widgetType {
        case .ACTION_CLIPBOARD, .ACTION_DRAWER, .ACTION_KEYBOARD:
            onTapAction?()
        case .SCROLL_WHEEL where !wheelScrolled:
            onScrollStep?(endPoint.y < bounds.height / 2 ? 1 : -1)
        default:
            break
        }
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let activeTouch, touches.contains(activeTouch) else { return }
        releaseInput()
    }

    private func cancelLongPress() {
        longPressWork?.cancel()
        longPressWork = nil
    }

    func releaseInput() {
        cancelLongPress()
        activeTouch = nil
        downSignature = nil
        dragUnlocked = false
        longPressFired = false
        if !pressedKeys.isEmpty {
            for code in pressedKeys.reversed() { onRawKey?(code, false) }
            pressedKeys.removeAll()
        }
        if let btn = heldButton {
            heldButton = nil
            onMouseButton?(btn, false)
        }
        applyHighlight(false)
    }

    private final class WheelTrackView: UIView {
        private var phase: CGFloat = 0

        override init(frame: CGRect) {
            super.init(frame: frame)
            isOpaque = false
            backgroundColor = .clear
        }

        required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

        func advance(_ dy: CGFloat) {
            phase = (phase + dy * 0.4).truncatingRemainder(dividingBy: 8)
            setNeedsDisplay()
        }

        override func draw(_ rect: CGRect) {
            guard let ctx = UIGraphicsGetCurrentContext() else { return }
            let cx = bounds.midX
            let color = UIColor(red: 0xED / 255, green: 0xED / 255, blue: 0xEF / 255, alpha: 0.94).cgColor
            ctx.setStrokeColor(color)
            ctx.setLineWidth(1.6)
            ctx.setLineCap(.round)
            ctx.setLineJoin(.round)

            // 上箭头
            let topY: CGFloat = 8
            ctx.move(to: CGPoint(x: cx - 4, y: topY + 3.5))
            ctx.addLine(to: CGPoint(x: cx, y: topY))
            ctx.addLine(to: CGPoint(x: cx + 4, y: topY + 3.5))
            ctx.strokePath()

            // 下箭头
            let botY = bounds.height - 8
            ctx.move(to: CGPoint(x: cx - 4, y: botY - 3.5))
            ctx.addLine(to: CGPoint(x: cx, y: botY))
            ctx.addLine(to: CGPoint(x: cx + 4, y: botY - 3.5))
            ctx.strokePath()

            // 滚纹
            let trackTop = topY + 10
            let trackBot = botY - 10
            if trackBot > trackTop + 6 {
                ctx.saveGState()
                ctx.clip(to: [CGRect(x: cx - 6, y: trackTop, width: 12, height: trackBot - trackTop)])
                ctx.setStrokeColor(UIColor(white: 1, alpha: 0.55).cgColor)
                ctx.setLineWidth(1.4)
                var y = trackTop - 8 + phase
                while y <= trackBot + 8 {
                    ctx.move(to: CGPoint(x: cx - 4.5, y: y))
                    ctx.addLine(to: CGPoint(x: cx + 4.5, y: y))
                    y += 8
                }
                ctx.strokePath()
                ctx.restoreGState()
            }
        }
    }
}

/// 外层容器：只有落在子按键上的触摸由本层接收，其余触摸全部穿透给底下的远程画面手势层。
final class FloatingKeymapHostView: UIView {
    private var widgetViews: [String: FloatingWidgetView] = [:]
    private var mouseButtonOwners: [RemoteMouseInput.Button: Set<String>] = [:]
    private var order: [FloatingKeymapWidget] = []
    private var globalScale: Double = 1.0
    private var currentPlatform: String = "windows"

    override init(frame: CGRect) {
        super.init(frame: frame)
        isMultipleTouchEnabled = true
        isOpaque = false
        backgroundColor = .clear
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        for view in widgetViews.values where !view.isHidden {
            let expanded = view.frame.insetBy(dx: -2, dy: -2)
            if expanded.contains(point) { return true }
        }
        return false
    }

    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        let hit = super.hitTest(point, with: event)
        // 只返回子控件，不让容器本身吞掉任何触摸。
        return (hit === self) ? nil : hit
    }

    func configure(widgets: [FloatingKeymapWidget], platform: String, globalScale: Double,
                   onRawKey: @escaping (Int, Bool) -> Void,
                   onMouseButton: @escaping (RemoteMouseInput.Button, Bool) -> Void,
                   onMouseDrag: @escaping (CGSize) -> Void,
                   onScrollStep: @escaping (Int) -> Void,
                   onTapAction: @escaping (FloatingKeymapWidget) -> Void,
                   onOpenClipboard: @escaping () -> Void) {
        let activeIDs = Set(widgets.map { $0.id })
        for (id, view) in widgetViews where !activeIDs.contains(id) {
            view.releaseInput()
            view.removeFromSuperview()
            widgetViews.removeValue(forKey: id)
        }
        order = widgets
        self.globalScale = globalScale
        self.currentPlatform = platform
        for w in widgets {
            let view = widgetViews[w.id] ?? {
                let v = FloatingWidgetView(widget: w)
                v.platform = platform
                widgetViews[w.id] = v
                addSubview(v)
                return v
            }()
            bringSubviewToFront(view)
            view.onRawKey = onRawKey
            view.onMouseButton = { [weak self, id = w.id] button, down in
                guard let self else { return }
                if down {
                    if self.mouseButtonOwners[button, default: []].insert(id).inserted,
                       self.mouseButtonOwners[button]?.count == 1 {
                        onMouseButton(button, true)
                    }
                } else if self.mouseButtonOwners[button]?.remove(id) != nil,
                          self.mouseButtonOwners[button]?.isEmpty == true {
                    self.mouseButtonOwners.removeValue(forKey: button)
                    onMouseButton(button, false)
                }
            }
            view.onMouseDrag = onMouseDrag
            view.onScrollStep = onScrollStep
            view.onTapAction = { onTapAction(w) }
            view.onOpenClipboard = onOpenClipboard
        }
        setNeedsLayout()
        layoutIfNeeded()
    }

    func releaseAllInputs() {
        for v in widgetViews.values { v.releaseInput() }
    }

    private func effectiveBaseDp(_ w: FloatingKeymapWidget, _ scale: CGFloat) -> CGFloat {
        max(24, min(88, (CGFloat(w.sizeDp) * scale).rounded()))
    }

    private func widgetSize(_ w: FloatingKeymapWidget, scale: CGFloat, height: CGFloat) -> CGSize {
        let base = effectiveBaseDp(w, scale)
        if w.widgetType == .SCROLL_WHEEL {
            let width = max(20, (base * 0.84).rounded())
            let h = min((base * 1.95).rounded(), height > 0 ? height * 0.55 : base * 1.95)
            return CGSize(width: width, height: max(1, h))
        }
        return CGSize(width: base, height: base)
    }

    private func computeFitScale(in size: CGSize) -> CGFloat {
        var scale = CGFloat(globalScale)
        guard size.width > 0, size.height > 0, !order.isEmpty else { return scale }
        let shortSide = min(size.width, size.height)
        if shortSide < 360 { scale *= max(0.45, shortSide / 360) }
        let margin: CGFloat = 6
        let gap: CGFloat = 2
        for _ in 0..<18 {
            var frames: [CGRect] = []
            var fits = true
            for w in order {
                let sz = widgetSize(w, scale: scale, height: size.height)
                if sz.width > size.width - 2 * margin || sz.height > size.height - 2 * margin {
                    fits = false
                    break
                }
                let cx = CGFloat(w.normX) * size.width
                let cy = CGFloat(w.normY) * size.height
                let x = min(max(cx - sz.width / 2, margin), max(margin, size.width - sz.width - margin))
                let y = min(max(cy - sz.height / 2, margin), max(margin, size.height - sz.height - margin))
                frames.append(CGRect(origin: CGPoint(x: x, y: y), size: sz))
            }
            if fits {
                for i in 0..<frames.count where fits {
                    for j in (i + 1)..<frames.count {
                        if frames[i].insetBy(dx: -gap, dy: -gap).intersects(frames[j]) {
                            fits = false
                            break
                        }
                    }
                }
            }
            if fits { return scale }
            scale *= 0.88
            if scale <= 0.22 { return 0.22 }
        }
        return scale
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let margin: CGFloat = 6
        let fitScale = computeFitScale(in: bounds.size)
        let platform = currentPlatform
        for w in order {
            guard let view = widgetViews[w.id] else { continue }
            view.isHidden = false
            let sz = widgetSize(w, scale: fitScale, height: bounds.height)
            let cx = CGFloat(w.normX) * bounds.width
            let cy = CGFloat(w.normY) * bounds.height
            let x = min(max(cx - sz.width / 2, margin), max(margin, bounds.width - sz.width - margin))
            let y = min(max(cy - sz.height / 2, margin), max(margin, bounds.height - sz.height - margin))
            view.frame = CGRect(origin: CGPoint(x: x, y: y), size: sz)
            view.update(widget: w, platform: platform, width: sz.width)
        }
    }
}

@MainActor struct FloatingKeymapOverlayRepresentable: UIViewRepresentable {
    @ObservedObject var store: FloatingKeymapStoreModel
    var platform: String
    var viewOnly: Bool
    var suppressed: Bool = false
    var mouseInput: RemoteMouseInput
    var onRawKey: (Int, Bool) -> Void
    var onPaste: () -> Void
    var onOpenMenu: () -> Void
    var onToggleKeyboard: () -> Void
    var onOpenClipboard: () -> Void

    func makeUIView(context: Context) -> FloatingKeymapHostView {
        let v = FloatingKeymapHostView()
        mouseInput.floatingKeymap = v
        v.isHidden = true
        return v
    }

    func updateUIView(_ view: FloatingKeymapHostView, context: Context) {
        let isSuppressed = viewOnly || suppressed || !store.state.enabled
        if isSuppressed {
            view.releaseAllInputs()
            view.isHidden = true
            return
        }
        view.isHidden = false
        view.configure(
            widgets: store.activeProfile.widgets,
            platform: platform,
            globalScale: store.state.globalScale,
            onRawKey: onRawKey,
            onMouseButton: { btn, down in
                mouseInput.setVirtualButton(btn, down: down)
            },
            onMouseDrag: { delta in
                mouseInput.moveVirtualPointer(by: delta, sendMove: true, ballistic: false)
            },
            onScrollStep: { dir in
                mouseInput.scroll(dir)
            },
            onTapAction: { w in
                switch w.widgetType {
                case .ACTION_CLIPBOARD: onPaste()
                case .ACTION_DRAWER: onOpenMenu()
                case .ACTION_KEYBOARD: onToggleKeyboard()
                default: break
                }
            },
            onOpenClipboard: onOpenClipboard
        )
    }

    static func dismantleUIView(_ uiView: FloatingKeymapHostView, coordinator: ()) {
        uiView.releaseAllInputs()
    }
}

// MARK: - 紧凑方案列表弹窗（入口跳转全屏所见即所得编辑器）

@MainActor struct FloatingKeymapEditorSheet: View {
    @ObservedObject var session: RemoteSessionModel
    @ObservedObject var store: FloatingKeymapStoreModel
    var onOpenFullScreen: () -> Void
    var onCloseOverlay: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var newProfileName = ""

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if store.saveFailed {
                        Text("悬浮按键方案过大或格式无效，未保存本次更改").foregroundStyle(MobileTheme.error)
                    }
                    Toggle("开启悬浮自定义按键", isOn: Binding(
                        get: { store.state.enabled },
                        set: { store.setEnabled($0) }
                    ))
                    Text("与安卓版按键格式完全兼容：单指按住悬浮键的同时，另一根手指仍可自由触控远端画面。")
                        .font(.caption)
                        .foregroundStyle(MobileTheme.secondary)
                }
                .listRowBackground(MobileTheme.surface)

                Section("按键方案（\(store.state.profiles.count)/16）") {
                    ForEach(store.state.profiles) { p in
                        Button {
                            store.selectProfile(p.id)
                        } label: {
                            HStack {
                                Text(p.name).foregroundStyle(MobileTheme.ink)
                                Spacer()
                                Text("\(p.widgets.count) 键")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(MobileTheme.secondary)
                                if p.id == store.state.activeProfileId {
                                    Image(systemName: "checkmark").foregroundStyle(MobileTheme.accent)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                    }
                    HStack {
                        TextField("新建方案名称", text: $newProfileName)
                        Button("新建") {
                            store.createProfile(name: newProfileName)
                            newProfileName = ""
                        }
                        .disabled(store.state.profiles.count >= 16)
                    }
                    Button("复制当前方案") { store.duplicateActiveProfile() }
                        .disabled(store.state.profiles.count >= 16)
                    Button("删除当前方案", role: .destructive) { store.deleteActiveProfile() }
                }
                .listRowBackground(MobileTheme.surface)

                Section {
                    Button {
                        onCloseOverlay()
                        dismiss()
                        DispatchQueue.main.async { onOpenFullScreen() }
                    } label: {
                        Label("打开全屏编辑器", systemImage: "rectangle.expand.vertical")
                    }
                } footer: {
                    Text("全屏编辑器直接叠加在实时画面上，可拖拽调整位置、尺寸与透明度。")
                }
                .listRowBackground(MobileTheme.surface)
            }
            .mobileListBackground()
            .navigationTitle("悬浮按键方案")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("完成") {
                        onCloseOverlay()
                        dismiss()
                    }
                }
            }
            .safeAreaInset(edge: .bottom) { KeymapNotice(message: session.floatingToastMessage) }
        }
    }
}
