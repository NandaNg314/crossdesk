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
        let canTap = !bindingCancelled && downSignature == InputSignature(widget) && inBounds && travel <= 24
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

    func releaseInput() {
        activeTouch = nil
        downSignature = nil
        dragUnlocked = false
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
                   onTapAction: @escaping (FloatingKeymapWidget) -> Void) {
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
                mouseInput.moveVirtualPointer(by: delta, sendMove: true)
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
            }
        )
    }

    static func dismantleUIView(_ uiView: FloatingKeymapHostView, coordinator: ()) {
        uiView.releaseAllInputs()
    }
}

// MARK: - 悬浮按键编辑器（含方案 B 电脑中转同步）

@MainActor struct FloatingKeymapEditorSheet: View {
    @ObservedObject var session: RemoteSessionModel
    @ObservedObject var store: FloatingKeymapStoreModel
    var onUploadToHost: () -> Void
    var onFetchFromHost: () -> Void
    var onCloseOverlay: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var selectedWidgetId: String?
    @State private var showImportExport = false
    @State private var jsonDraft = ""
    @State private var newProfileName = ""

    private var profile: FloatingKeymapProfile { store.activeProfile }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if store.saveFailed {
                        Text("悬浮按键方案过大或格式无效，未保存本次更改").foregroundStyle(.red)
                    }
                    Toggle("开启悬浮自定义按键", isOn: Binding(
                        get: { store.state.enabled },
                        set: { store.setEnabled($0) }
                    ))
                    Text("与安卓版按键格式完全兼容：单指按住悬浮键的同时，另一根手指仍可自由触控远端画面。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }

                Section("按键方案") {
                    Picker("当前方案", selection: Binding(
                        get: { profile.id },
                        set: { store.selectProfile($0) }
                    )) {
                        ForEach(store.state.profiles) { p in
                            Text(p.name).tag(p.id)
                        }
                    }
                    HStack {
                        TextField("新建方案名称", text: $newProfileName)
                        Button("新建") {
                            store.createProfile(name: newProfileName)
                            newProfileName = ""
                        }
                        .disabled(store.state.profiles.count >= 16)
                    }
                    HStack {
                        Button("复制当前方案") { store.duplicateActiveProfile() }
                            .disabled(store.state.profiles.count >= 16)
                        Spacer()
                        Button("删除当前方案", role: .destructive) { store.deleteActiveProfile() }
                    }

                    VStack(alignment: .leading) {
                        HStack {
                            Text("整体缩放")
                            Spacer()
                            Text(String(format: "%.0f%%", store.state.globalScale * 100))
                                .foregroundStyle(.secondary)
                        }
                        Slider(value: Binding(
                            get: { store.state.globalScale },
                            set: { store.updateGlobal(scale: $0) }
                        ), in: 0.75...1.50, step: 0.05)
                    }
                    VStack(alignment: .leading) {
                        HStack {
                            Text("按键不透明度")
                            Spacer()
                            Text(String(format: "%.0f%%", store.state.globalOpacity * 100))
                                .foregroundStyle(.secondary)
                        }
                        Slider(value: Binding(
                            get: { store.state.globalOpacity },
                            set: { store.updateGlobal(opacity: $0) }
                        ), in: 0.20...1.00, step: 0.02)
                    }
                    HStack {
                        Button("恢复默认键位布局") { store.resetToDefaultWidgets() }
                    }
                }

                // 方案 B：通过被控端（Windows 电脑）中转存档同步按键方案
                Section {
                    Button {
                        onUploadToHost()
                    } label: {
                        Label("上传按键方案到电脑中转", systemImage: "arrow.up.circle")
                    }
                    .disabled(!session.isConnected || session.viewOnly)

                    Button {
                        onFetchFromHost()
                    } label: {
                        Label("从电脑拉取按键方案", systemImage: "arrow.down.circle")
                    }
                    .disabled(!session.isConnected)

                    Button {
                        jsonDraft = store.exportJSONString()
                        showImportExport = true
                    } label: {
                        Label("导入 / 导出安卓悬浮按键 JSON", systemImage: "doc.text")
                    }

                    Text(session.remotePlatform == .unknown
                         ? "当前未识别远端系统类型，上传将仅同步悬浮按键（不影响电脑端已存键盘映射）。"
                         : "手机（安卓）连上新版电脑点「上传」，iPad 连同一台电脑点「从电脑拉取」，即可把安卓上的整套按键和键盘映射同步过来。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                } header: {
                    Text("跨设备同步（经被控电脑中转）")
                }

                Section("拖动调整按键位置") {
                    PositionCanvas(widgets: profile.widgets, selectedId: $selectedWidgetId) { id, x, y in
                        var list = profile.widgets
                        if let idx = list.firstIndex(where: { $0.id == id }) {
                            list[idx].normX = x
                            list[idx].normY = y
                            store.updateProfile(widgets: list)
                        }
                    }
                }

                Section("悬浮按键（\(profile.widgets.count)/48）") {
                    ForEach(profile.widgets) { w in
                        DisclosureGroup(isExpanded: Binding(
                            get: { selectedWidgetId == w.id },
                            set: { expanded in selectedWidgetId = expanded ? w.id : nil }
                        )) {
                            widgetEditor(w)
                        } label: {
                            HStack {
                                Text(w.displayLabel(platform: session.remotePlatform.rawValue))
                                    .font(.subheadline.weight(.medium))
                                Spacer()
                                Text(w.widgetType.defaultTitle)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                    Menu {
                        ForEach(FloatingWidgetType.allCases, id: \.self) { type in
                            Button(type.defaultTitle) { addWidget(type) }
                        }
                    } label: {
                        Label("添加悬浮按键", systemImage: "plus")
                    }
                    .disabled(profile.widgets.count >= 48)
                }
            }
            .onValueChange(of: profile.id) { _ in selectedWidgetId = nil }
            .onValueChange(of: profile.widgets.map(\.id)) { ids in
                if let selectedWidgetId, !ids.contains(selectedWidgetId) { self.selectedWidgetId = nil }
            }
            .navigationTitle("悬浮自定义按键")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") {
                        onCloseOverlay()
                        dismiss()
                    }
                }
            }
            .sheet(isPresented: $showImportExport) {
                NavigationStack {
                    VStack(spacing: 12) {
                        Text("可直接粘贴安卓端导出的 FloatingKeymap JSON，或与电脑互导：")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .padding(.horizontal)
                        TextEditor(text: $jsonDraft)
                            .font(.system(size: 12, design: .monospaced))
                            .frame(minHeight: 220)
                            .overlay(RoundedRectangle(cornerRadius: 8).stroke(Color.secondary.opacity(0.25)))
                            .padding(.horizontal)
                        Button("校验并应用此 JSON") {
                            Task { @MainActor in applyImportedJSON() }
                        }
                        .buttonStyle(.borderedProminent)
                        Spacer()
                    }
                    .padding(.top, 12)
                    .navigationTitle("按键 JSON")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("关闭") { showImportExport = false }
                        }
                    }
                }
                .safeAreaInset(edge: .bottom) { KeymapNotice(message: session.floatingToastMessage) }
                .presentationDetents([.large])
            }
        }
        .safeAreaInset(edge: .bottom) { KeymapNotice(message: session.floatingToastMessage) }
    }

    @ViewBuilder
    private func widgetEditor(_ w: FloatingKeymapWidget) -> some View {
        let binding = Binding<FloatingKeymapWidget>(
            get: { store.activeProfile.widgets.first(where: { $0.id == w.id }) ?? w },
            set: { newVal in
                var list = store.activeProfile.widgets
                if let idx = list.firstIndex(where: { $0.id == w.id }) {
                    let old = list[idx]
                    var next = newVal
                    if old.type != next.type || old.key != next.key || old.modifiers != next.modifiers {
                        if next.label == old.automaticLabel(platform: session.remotePlatform.rawValue) {
                            next.label = ""
                        }
                    }
                    list[idx] = next
                    store.updateProfile(widgets: list)
                }
            }
        )
        let typeBinding = Binding<FloatingWidgetType>(
            get: { binding.wrappedValue.widgetType },
            set: { type in
                var next = binding.wrappedValue
                let oldType = next.widgetType
                let wasKey = oldType == .SINGLE_KEY || oldType == .COMBO_KEY
                next.type = type.rawValue
                switch type {
                case .SINGLE_KEY:
                    if !wasKey || next.key == 0 { next.key = 0x09 }
                    next.modifiers = []
                case .COMBO_KEY:
                    if !wasKey || next.key == 0 { next.key = 65 }
                    if oldType != .COMBO_KEY { next.modifiers = [0xA2] }
                default:
                    next.key = 0
                    next.modifiers = []
                }
                binding.wrappedValue = next
            }
        )
        let keyBinding = Binding<Int>(
            get: { binding.wrappedValue.key },
            set: { key in
                var next = binding.wrappedValue
                next.key = key
                binding.wrappedValue = next
            }
        )
        Group {
            TextField("显示文字（留空自动命名）", text: binding.label)
            Picker("类型", selection: typeBinding) {
                ForEach(FloatingWidgetType.allCases, id: \.rawValue) { t in
                    Text(t.defaultTitle).tag(t)
                }
            }
            if w.widgetType == .SINGLE_KEY || w.widgetType == .COMBO_KEY {
                Picker("按键", selection: keyBinding) {
                    let entries = FloatingKeymapCatalog.catalogEntries
                    if !entries.contains(where: { $0.id == w.key }) {
                        Text(w.key == 0 ? "未设置" : FloatingKeymapCatalog.keyLabel(w.key, platform: session.remotePlatform.rawValue)).tag(w.key)
                    }
                    ForEach(entries) { entry in
                        Text(entry.label).tag(entry.id)
                    }
                }
            }
            if w.widgetType == .COMBO_KEY {
                VStack(alignment: .leading, spacing: 6) {
                    Text("组合修饰键")
                    HStack {
                        ForEach(FloatingKeymapCatalog.modifierOptions) { item in
                            let on = w.modifiers.contains(item.id)
                            Button(item.label) {
                                var next = binding.wrappedValue
                                if on {
                                    next.modifiers.removeAll { $0 == item.id }
                                } else {
                                    next.modifiers.append(item.id)
                                }
                                binding.wrappedValue = next
                            }
                            .buttonStyle(.bordered)
                            .tint(on ? .blue : .gray)
                        }
                    }
                }
            }
            Stepper("尺寸：\(w.sizeDp) dp", value: Binding(
                get: { w.sizeDp },
                set: { val in var n = binding.wrappedValue; n.sizeDp = val; binding.wrappedValue = n }
            ), in: 36...88, step: 2)
            Stepper("X 位置：\(Int(w.normX * 100))%", value: Binding(
                get: { w.normX },
                set: { val in var n = binding.wrappedValue; n.normX = val; binding.wrappedValue = n }
            ), in: 0.04...0.96, step: 0.02)
            Stepper("Y 位置：\(Int(w.normY * 100))%", value: Binding(
                get: { w.normY },
                set: { val in var n = binding.wrappedValue; n.normY = val; binding.wrappedValue = n }
            ), in: 0.06...0.94, step: 0.02)
            Button("删除此按键", role: .destructive) {
                store.updateProfile(widgets: profile.widgets.filter { $0.id != w.id })
                if selectedWidgetId == w.id { selectedWidgetId = nil }
            }
        }
    }

    private func freeSlot(in widgets: [FloatingKeymapWidget]) -> (x: Double, y: Double) {
        // 56 candidates for at most 47 existing widgets. In a crowded custom
        // layout use the candidate with the largest nearest-neighbor distance.
        var best = (x: 0.08, y: 0.11)
        var bestDistance = -1.0
        for row in 0..<7 {
            for column in 0..<8 {
                let x = 0.08 + Double(column) * 0.12
                let y = 0.11 + Double(row) * 0.13
                let distance = widgets.reduce(Double.infinity) {
                    min($0, hypot(x - $1.normX, y - $1.normY))
                }
                if distance >= 0.115 { return (x, y) }
                if distance > bestDistance {
                    best = (x, y)
                    bestDistance = distance
                }
            }
        }
        return best
    }

    private func addWidget(_ type: FloatingWidgetType) {
        var list = profile.widgets
        let slot = freeSlot(in: list)
        var w = FloatingKeymapWidget(type: type.rawValue, label: "", normX: slot.x, normY: slot.y)
        switch type {
        case .SINGLE_KEY:
            w.key = 0x09
        case .COMBO_KEY:
            w.key = 65
            w.modifiers = [0xA2]
            w.sizeDp = 50
        case .MOUSE_LEFT, .MOUSE_RIGHT, .MOUSE_MIDDLE:
            w.sizeDp = 50
        case .SCROLL_WHEEL:
            w.sizeDp = 46
        case .ACTION_CLIPBOARD, .ACTION_DRAWER, .ACTION_KEYBOARD:
            break
        }
        list.append(w)
        store.updateProfile(widgets: list)
        selectedWidgetId = w.id
    }

    private func applyImportedJSON() {
        let data = Data(jsonDraft.utf8)
        guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              root["data"] == nil,
              let profiles = root["profiles"] as? [[String: Any]], !profiles.isEmpty else {
            session.showFloatingToast("请粘贴悬浮按键布局 JSON（含 profiles 字段），而不是中转存档报文")
            return
        }
        guard let parsed = try? JSONDecoder().decode(FloatingKeymapState.self, from: data),
              store.replaceState(parsed) else {
            session.showFloatingToast("按键 JSON 格式无效或过大")
            return
        }
        selectedWidgetId = nil
        showImportExport = false
        session.showFloatingToast("已应用悬浮按键方案")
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
                .foregroundStyle(Color(red: 0xED / 255, green: 0xED / 255, blue: 0xEF / 255))
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
                .background(
                    Color(red: 0x16 / 255, green: 0x16 / 255, blue: 0x1A / 255).opacity(0.94),
                    in: RoundedRectangle(cornerRadius: 12, style: .continuous)
                )
                .overlay {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .strokeBorder(Color.white.opacity(0.14), lineWidth: 0.8)
                }
                .shadow(color: .black.opacity(0.28), radius: 8, y: 3)
                .padding(.horizontal)
        }
    }
}

/// 编辑器内的可视化位置预览画布（支持手指直接拖动图标调位置）。
private struct PositionCanvas: View {
    let widgets: [FloatingKeymapWidget]
    @Binding var selectedId: String?
    let onMove: (String, Double, Double) -> Void

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width
            let h = geo.size.height
            ZStack {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(Color(red: 0x12 / 255, green: 0x12 / 255, blue: 0x15 / 255))
                ForEach(widgets) { widget in
                    let isSel = selectedId == widget.id
                    Text(widget.label.isEmpty ? String(widget.displayLabel(platform: "windows").prefix(4)) : String(widget.label.prefix(4)))
                        .font(.system(size: 10, weight: .semibold))
                        .foregroundStyle(.white)
                        .lineLimit(1)
                        .padding(.horizontal, 6)
                        .frame(width: isSel ? 52 : 44, height: 30)
                        .background(
                            Capsule().fill(isSel ? Color(red: 0x0A / 255, green: 0x84 / 255, blue: 1.0) : Color.white.opacity(0.18))
                        )
                        .position(x: widget.normX * w, y: widget.normY * h)
                        .gesture(
                            DragGesture(minimumDistance: 0)
                                .onChanged { value in
                                    selectedId = widget.id
                                    let nx = min(max(Double(value.location.x / max(w, 1)), 0.04), 0.96)
                                    let ny = min(max(Double(value.location.y / max(h, 1)), 0.06), 0.94)
                                    onMove(widget.id, nx, ny)
                                }
                        )
                }
            }
        }
        .frame(height: 200)
    }
}
