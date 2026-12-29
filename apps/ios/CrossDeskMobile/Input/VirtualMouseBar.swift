import SwiftUI
import UIKit

private enum MousePalette {
    static let bodyTop = UIColor(red: 0x26 / 255.0, green: 0x26 / 255.0, blue: 0x2E / 255.0, alpha: 0.94)
    static let bodyBottom = UIColor(red: 0x18 / 255.0, green: 0x18 / 255.0, blue: 0x1E / 255.0, alpha: 0.94)
    static let badgeFill = UIColor(red: 0x1E / 255.0, green: 0x1E / 255.0, blue: 0x26 / 255.0, alpha: 0.92)
    static let closeFill = UIColor(red: 0x1E / 255.0, green: 0x1E / 255.0, blue: 0x26 / 255.0, alpha: 0.94)
    static let controlFill = UIColor(red: 0x2A / 255.0, green: 0x2A / 255.0, blue: 0x34 / 255.0, alpha: 0.95)
    static let accent = UIColor(red: 0x0A / 255.0, green: 0x84 / 255.0, blue: 0xFF / 255.0, alpha: 1.0)
    static let pressHighlight = UIColor(red: 0x0A / 255.0, green: 0x84 / 255.0, blue: 0xFF / 255.0, alpha: 0.42)
    static let palmHighlight = UIColor(red: 0x0A / 255.0, green: 0x84 / 255.0, blue: 0xFF / 255.0, alpha: 0.18)
    static let wheelHighlight = UIColor(red: 0x0A / 255.0, green: 0x84 / 255.0, blue: 0xFF / 255.0, alpha: 0.24)
    static let rimStroke = UIColor(white: 1.0, alpha: 0.36)
    static let strongRim = UIColor(white: 1.0, alpha: 0.38)
    static let seamStroke = UIColor(white: 1.0, alpha: 0.20)
    static let controlStroke = UIColor(white: 1.0, alpha: 0.26)
    static let iconPrimary = UIColor(red: 0xF5 / 255.0, green: 0xF5 / 255.0, blue: 0xF7 / 255.0, alpha: 1.0)
    static let iconMuted = UIColor(red: 0xB8 / 255.0, green: 0xB8 / 255.0, blue: 0xC2 / 255.0, alpha: 1.0)
    static let glyphCutout = UIColor(red: 0x18 / 255.0, green: 0x18 / 255.0, blue: 0x1E / 255.0, alpha: 1.0)
}

/// The arrow tip and the video pixel underneath it share one normalized target.
struct VirtualMouseLayout {
    let fixedPointer: Bool
    let expanded: Bool
    let isCompact: Bool
    let bodySize: CGSize
    let size: CGSize
    let target: CGPoint
    let targetBounds: CGRect
    let center: CGPoint
    let fixedHotspotOnSurface: CGPoint?
    let arrowOffset: CGSize
    let pan: CGSize

    init(video: CGRect, surface: CGRect, controls: CGSize, keyboard: CGRect?, target preferred: CGPoint?,
         fixedPicture: Bool = false, fixedPointer: Bool = false, followsPointer: Bool = false,
         fillScreen: Bool = false,
         manualCenter: CGPoint? = nil,
         collapsedCenter: CGPoint? = nil,
         targetBounds: CGRect = RemoteMouseInput.desktopBounds,
         expanded: Bool = true,
         isCompact: Bool = false) {
        self.targetBounds = targetBounds
        self.fixedPointer = fixedPointer
        self.expanded = expanded
        self.isCompact = isCompact
        let collapsedSide: CGFloat = isCompact ? 36 : 40
        let body = isCompact ? CGSize(width: 58, height: 68) : CGSize(width: 72, height: 84)
        let closeGap: CGFloat = isCompact ? 3 : 4
        let closeBadge: CGFloat = isCompact ? 18 : 20
        self.bodySize = body
        let size = expanded
            ? CGSize(width: body.width + closeGap + closeBadge, height: body.height)
            : CGSize(width: collapsedSide, height: collapsedSide)
        self.size = size
        let margin: CGFloat = 6
        let maxX = max(margin, controls.width - size.width - margin)
        let maxY = max(margin, controls.height - size.height - margin)
        func avoidingKeyboard(x: CGFloat, y: CGFloat) -> CGFloat {
            let headroom = fixedPointer ? VirtualMouseBar.pointerLift + VirtualMouseBar.pinnedHotspotInset : 0
            let frame = CGRect(x: x, y: y - headroom, width: size.width, height: size.height + headroom)
            guard let keyboard, keyboard.intersects(frame) else { return y }
            let above = keyboard.minY - size.height - 6
            if followsPointer && keyboard.maxY + headroom + 6 > maxY { return min(above, maxY) }
            return above >= headroom || keyboard.maxY + headroom + 6 > maxY
                ? min(max(above, min(headroom, maxY)), maxY) : keyboard.maxY + headroom + 6
        }
        if !expanded {
            fixedHotspotOnSurface = nil
            target = (preferred ?? CGPoint(x: 0.5, y: 0.5)).clamped(to: targetBounds)
            let defaultX = max(margin, controls.width - size.width - 12) + size.width / 2
            let defaultY = controls.height * 0.52
            let desired = collapsedCenter ?? CGPoint(x: defaultX, y: defaultY)
            let x = min(max(desired.x - size.width / 2, margin), maxX)
            let y = avoidingKeyboard(x: x, y: min(max(desired.y - size.height / 2, margin), maxY))
            center = CGPoint(x: x + size.width / 2, y: y + size.height / 2)
            arrowOffset = .zero
            pan = .zero
            return
        }
        if fixedPointer {
            let fitted = RemoteVideoGeometry.videoRect(containerSize: surface.size, videoSize: video.size, fill: fillScreen)?
                .offsetBy(dx: surface.minX, dy: surface.minY) ?? video
            let inset = VirtualMouseBar.pinnedHotspotInset
            let x = min(maxX, max(0, fitted.maxX - min(inset, fitted.width / 2) - inset))
            let tipY = fitted.maxY - min(VirtualMouseBar.pointerLift, fitted.height / 2)
            let proposed = max(0, min(maxY, controls.height * 0.8 - size.height, tipY + VirtualMouseBar.pointerLift))
            let y = avoidingKeyboard(x: x, y: proposed)
            center = CGPoint(x: x + size.width / 2, y: y + size.height / 2)
            let tip = CGPoint(x: x + inset, y: max(0, y - VirtualMouseBar.pointerLift))
            fixedHotspotOnSurface = CGPoint(x: tip.x - surface.minX, y: tip.y - surface.minY)
            arrowOffset = CGSize(width: tip.x - x, height: tip.y - y)
            target = CGPoint(x: (tip.x - video.minX) / video.width,
                             y: (tip.y - video.minY) / video.height).clamped(to: targetBounds)
            pan = .zero
            return
        }
        fixedHotspotOnSurface = nil
        target = (preferred ?? CGPoint(x: 0.5, y: 0.5)).clamped(to: targetBounds)
        let projected = CGPoint(x: video.minX + target.x * video.width, y: video.minY + target.y * video.height)
        if followsPointer {
            // 1:1 对齐 Android UU 远程刚性耦合：机身紧贴光标左上肩（offsetX=+10/12, offsetY=-2），
            // 光标可自由到达 0..1 边缘，机身停靠安全区内且不拉扯桌面画面。
            let offsetX: CGFloat = isCompact ? 10 : 12
            let offsetY: CGFloat = -2
            let clampedX = min(max(projected.x + offsetX, margin), max(margin, controls.width - body.width - margin))
            let rawY = min(max(projected.y + offsetY, margin), max(margin, controls.height - body.height - margin))
            let clampedY = avoidingKeyboard(x: clampedX, y: rawY)
            center = CGPoint(x: clampedX + size.width / 2, y: clampedY + size.height / 2)
            arrowOffset = CGSize(width: projected.x - clampedX, height: projected.y - clampedY)
            pan = .zero
            return
        }
        let tipX = min(max(projected.x, 0), max(0, controls.width - 1))
        let tipY = min(max(projected.y, 0), max(0, controls.height - 1))
        pan = fixedPicture ? .zero : RemoteVideoGeometry.boundedPointerPan(
            CGSize(width: tipX - projected.x, height: tipY - projected.y), video: video, surface: surface)
        let pointer = CGPoint(x: projected.x + pan.width, y: projected.y + pan.height)
        let x = min(max(manualCenter.map { $0.x - size.width / 2 } ?? maxX, 0), maxX)
        let proposed = manualCenter.map { $0.y - size.height / 2 } ?? maxY
        let y = avoidingKeyboard(x: x, y: min(max(proposed, 0), maxY))
        center = CGPoint(x: x + size.width / 2, y: y + size.height / 2)
        arrowOffset = CGSize(width: pointer.x - x, height: pointer.y - y)
    }
}

struct VirtualMouseBar: View {
    static let pointerLift: CGFloat = 24
    static let pinnedHotspotInset: CGFloat = 16
    let input: RemoteMouseInput
    let shape: Int
    let bitmap: RemoteCursorBitmap?
    let layout: VirtualMouseLayout
    let dragGrip: (CGSize) -> Void
    let finishGripDrag: (Bool) -> Void
    var expanded: Bool = true
    var isCompact: Bool = false
    var onSetExpanded: (Bool) -> Void = { _ in }

    var body: some View {
        VirtualMouseControls(
            input: input,
            expanded: expanded,
            isCompact: isCompact,
            dragGrip: dragGrip,
            finishGripDrag: finishGripDrag,
            onSetExpanded: onSetExpanded
        )
        .frame(width: layout.size.width, height: layout.size.height)
        .reportPrivacyControlFrame()
        .overlay(alignment: .topLeading) {
            if layout.fixedPointer && shape != 1, let bitmap {
                bitmap
                    .offset(x: layout.arrowOffset.width - bitmap.hotspot.x,
                            y: layout.arrowOffset.height - bitmap.hotspot.y)
                    .allowsHitTesting(false)
            } else if layout.fixedPointer && shape != 1 {
                let halfSide = RemoteCursorGlyph.side / 2
                let offset = RemoteCursorGlyph.hotspotOffset(for: shape)
                RemoteCursorGlyph(shape: shape)
                    .offset(x: layout.arrowOffset.width + offset.x - halfSide,
                            y: layout.arrowOffset.height + offset.y - halfSide)
                    .allowsHitTesting(false)
            }
        }
        .position(layout.center)
        .environment(\.layoutDirection, .leftToRight)
    }
}

private struct VirtualMouseControls: UIViewRepresentable {
    let input: RemoteMouseInput
    let expanded: Bool
    let isCompact: Bool
    let dragGrip: (CGSize) -> Void
    let finishGripDrag: (Bool) -> Void
    let onSetExpanded: (Bool) -> Void

    func makeUIView(context: Context) -> VirtualMouseBarView {
        VirtualMouseBarView(input: input)
    }

    func updateUIView(_ view: VirtualMouseBarView, context: Context) {
        view.configure(expanded: expanded, isCompact: isCompact)
        view.onDrag = dragGrip
        view.onDragEnded = finishGripDrag
        view.onSetExpanded = onSetExpanded
    }

    static func dismantleUIView(_ view: VirtualMouseBarView, coordinator: ()) {
        view.onDragEnded = nil
        view.onSetExpanded = nil
        view.input.releaseAll()
    }
}

private final class VirtualMouseBarView: UIView {
    let input: RemoteMouseInput
    var onDrag: ((CGSize) -> Void)? {
        didSet {
            collapsedBadge.onDrag = onDrag
            palmZone.onDrag = onDrag
            middleZone.onDrag = onDrag
        }
    }
    var onDragEnded: ((Bool) -> Void)? {
        didSet {
            collapsedBadge.onDragEnded = onDragEnded
            palmZone.onDragEnded = onDragEnded
            middleZone.onDragEnded = onDragEnded
        }
    }
    var onSetExpanded: ((Bool) -> Void)?

    private var expanded = true
    private var isCompact = false

    private let collapsedBadge = CollapsedMouseBadge()
    private let expandedShell = UIView()
    private let bodyContainer = UIView()
    private let silhouette = MouseSilhouetteView()
    private let leftPlate: PrimaryMousePlate
    private let rightPlate: PrimaryMousePlate
    private let palmZone = CoupledPalmZone()
    private let wheelZone: ScrollWheelZone
    private let middleZone: MiddleGripZone
    private let closeButton = UIButton(type: .custom)

    init(input: RemoteMouseInput) {
        self.input = input
        self.leftPlate = PrimaryMousePlate(button: .left, input: input)
        self.rightPlate = PrimaryMousePlate(button: .right, input: input)
        self.wheelZone = ScrollWheelZone(input: input)
        self.middleZone = MiddleGripZone(input: input)
        super.init(frame: .zero)
        isOpaque = false
        backgroundColor = .clear
        clipsToBounds = false
        isMultipleTouchEnabled = true

        // 1. 收起态圆形深色毛玻璃小徽章
        collapsedBadge.isHidden = true
        collapsedBadge.onTap = { [weak self] in
            self?.onSetExpanded?(true)
        }
        addSubview(collapsedBadge)

        // 2. 展开态 UU 远程俯视拟物鼠标
        expandedShell.isHidden = false
        expandedShell.backgroundColor = .clear
        expandedShell.clipsToBounds = false
        expandedShell.isMultipleTouchEnabled = true
        addSubview(expandedShell)

        bodyContainer.backgroundColor = .clear
        bodyContainer.isMultipleTouchEnabled = true
        bodyContainer.layer.shadowColor = UIColor.black.cgColor
        bodyContainer.layer.shadowOpacity = 0.36
        bodyContainer.layer.shadowRadius = 10
        bodyContainer.layer.shadowOffset = CGSize(width: 0, height: 4)
        expandedShell.addSubview(bodyContainer)

        silhouette.isUserInteractionEnabled = false
        bodyContainer.addSubview(silhouette)

        leftPlate.onStateChange = { [weak self] pressed in
            self?.silhouette.setButtonPressed(.left, pressed: pressed)
        }
        rightPlate.onStateChange = { [weak self] pressed in
            self?.silhouette.setButtonPressed(.right, pressed: pressed)
        }
        bodyContainer.addSubview(leftPlate)
        bodyContainer.addSubview(rightPlate)

        palmZone.onActiveChange = { [weak self] active in
            self?.silhouette.setPalmActive(active)
        }
        bodyContainer.addSubview(palmZone)

        wheelZone.onWheelChange = { [weak self] active, dir in
            self?.silhouette.setWheelState(active: active, dir: dir)
        }
        bodyContainer.addSubview(wheelZone)

        middleZone.onStateChange = { [weak self] middlePressed, palmActive in
            self?.silhouette.setButtonPressed(.middle, pressed: middlePressed)
            self?.silhouette.setPalmActive(palmActive)
        }
        bodyContainer.addSubview(middleZone)

        // 右肩外侧独立圆形 × 收起按钮
        closeButton.backgroundColor = MousePalette.closeFill
        closeButton.layer.borderColor = MousePalette.strongRim.cgColor
        closeButton.layer.borderWidth = 0.8
        closeButton.layer.shadowColor = UIColor.black.cgColor
        closeButton.layer.shadowOpacity = 0.32
        closeButton.layer.shadowRadius = 6
        closeButton.layer.shadowOffset = CGSize(width: 0, height: 2)
        let closeConfig = UIImage.SymbolConfiguration(pointSize: 9, weight: .semibold)
        closeButton.setImage(UIImage(systemName: "xmark", withConfiguration: closeConfig), for: .normal)
        closeButton.tintColor = MousePalette.iconPrimary
        closeButton.accessibilityLabel = NSLocalizedString("收起虚拟鼠标", comment: "")
        closeButton.addTarget(self, action: #selector(handleCollapse), for: .touchUpInside)
        expandedShell.addSubview(closeButton)

        input.didCancel = { [weak self] in
            self?.resetAllTouches()
        }
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    func configure(expanded: Bool, isCompact: Bool) {
        let changed = self.expanded != expanded || self.isCompact != isCompact
        self.expanded = expanded
        self.isCompact = isCompact
        collapsedBadge.isHidden = expanded
        expandedShell.isHidden = !expanded
        if changed {
            setNeedsLayout()
        }
        silhouette.setNeedsDisplay()
        collapsedBadge.setNeedsDisplay()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let collapsedSide: CGFloat = isCompact ? 36 : 40
        let bodySize = isCompact ? CGSize(width: 58, height: 68) : CGSize(width: 72, height: 84)
        let closeGap: CGFloat = isCompact ? 3 : 4
        let closeBadge: CGFloat = isCompact ? 18 : 20
        let scale = bodySize.width / 98.0

        collapsedBadge.frame = CGRect(x: 0, y: 0, width: collapsedSide, height: collapsedSide)

        expandedShell.frame = bounds
        let bodyFrame = CGRect(origin: .zero, size: bodySize)
        bodyContainer.frame = bodyFrame
        silhouette.frame = bodyContainer.bounds

        let seamY = (bodySize.height * 0.53).rounded()
        let halfW = bodySize.width * 0.5
        leftPlate.frame = CGRect(x: 0, y: 0, width: halfW, height: seamY)
        rightPlate.frame = CGRect(x: halfW, y: 0, width: bodySize.width - halfW, height: seamY)
        palmZone.frame = CGRect(x: 0, y: seamY, width: bodySize.width, height: bodySize.height - seamY)

        let wheelW = max(22, (30 * scale).rounded())
        let wheelH = max(24, (42 * scale).rounded())
        let wheelTop = max(3, (6 * scale).rounded())
        wheelZone.frame = CGRect(x: (bodySize.width - wheelW) * 0.5, y: wheelTop, width: wheelW, height: wheelH)

        let midW = max(22, (30 * scale).rounded())
        let midH = max(18, (26 * scale).rounded())
        middleZone.frame = CGRect(x: (bodySize.width - midW) * 0.5, y: seamY - midH * 0.5, width: midW, height: midH)

        let closeTop = max(3, (6 * scale).rounded())
        closeButton.frame = CGRect(x: bodySize.width + closeGap, y: closeTop, width: closeBadge, height: closeBadge)
        closeButton.layer.cornerRadius = closeBadge * 0.5
        silhouette.setNeedsDisplay()
        collapsedBadge.setNeedsDisplay()
    }

    @objc private func handleCollapse() {
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        input.releaseAll()
        onSetExpanded?(false)
    }

    private func resetAllTouches() {
        collapsedBadge.cancelTracking()
        leftPlate.cancelTracking()
        rightPlate.cancelTracking()
        palmZone.cancelTracking()
        wheelZone.cancelTracking()
        middleZone.cancelTracking()
        silhouette.resetAll()
    }
}

/// 收起态深色毛玻璃小圆徽章，内置白色填充 UU 鼠标矢量轮廓
private final class CollapsedMouseBadge: UIView {
    var onTap: (() -> Void)?
    var onDrag: ((CGSize) -> Void)?
    var onDragEnded: ((Bool) -> Void)?

    private var trackedTouch: UITouch?
    private var downPoint = CGPoint.zero
    private var lastPoint = CGPoint.zero
    private var moved = false
    private let dragSlop: CGFloat = 4.0

    init() {
        super.init(frame: .zero)
        isOpaque = false
        backgroundColor = .clear
        isMultipleTouchEnabled = false
        isAccessibilityElement = true
        accessibilityTraits = [.button]
        accessibilityLabel = NSLocalizedString("展开虚拟鼠标", comment: "")
        layer.shadowColor = UIColor.black.cgColor
        layer.shadowOpacity = 0.34
        layer.shadowRadius = 8
        layer.shadowOffset = CGSize(width: 0, height: 3)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func draw(_ rect: CGRect) {
        guard let ctx = UIGraphicsGetCurrentContext() else { return }
        let circleRect = bounds.insetBy(dx: 0.6, dy: 0.6)
        ctx.addEllipse(in: circleRect)
        ctx.setFillColor(MousePalette.badgeFill.cgColor)
        ctx.fillPath()
        ctx.addEllipse(in: circleRect)
        ctx.setStrokeColor(MousePalette.strongRim.cgColor)
        ctx.setLineWidth(1.0)
        ctx.strokePath()

        let gw = bounds.width * 0.50
        let gh = bounds.height * 0.58
        let gx = (bounds.width - gw) * 0.5
        let gy = (bounds.height - gh) * 0.5
        let bodyRect = CGRect(x: gx + gw * 0.14, y: gy + gh * 0.06, width: gw * 0.72, height: gh * 0.88)
        let bodyPath = UIBezierPath(roundedRect: bodyRect, cornerRadius: bodyRect.width * 0.48)
        ctx.setFillColor(MousePalette.iconPrimary.cgColor)
        ctx.addPath(bodyPath.cgPath)
        ctx.fillPath()

        // 顶部中缝
        let cx = bounds.midX
        ctx.setStrokeColor(MousePalette.glyphCutout.cgColor)
        ctx.setLineWidth(max(1.2, gw * 0.065))
        ctx.move(to: CGPoint(x: cx, y: bodyRect.minY))
        ctx.addLine(to: CGPoint(x: cx, y: bodyRect.minY + bodyRect.height * 0.42))
        ctx.strokePath()

        // 滚轮槽镂空
        let ww = bodyRect.width * 0.22
        let wh = bodyRect.height * 0.26
        let wy = bodyRect.minY + bodyRect.height * 0.13
        let wheelPath = UIBezierPath(roundedRect: CGRect(x: cx - ww * 0.5, y: wy, width: ww, height: wh),
                                     cornerRadius: ww * 0.5)
        ctx.setFillColor(MousePalette.glyphCutout.cgColor)
        ctx.addPath(wheelPath.cgPath)
        ctx.fillPath()
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard trackedTouch == nil, let touch = touches.first else { return }
        trackedTouch = touch
        downPoint = touch.location(in: window)
        lastPoint = downPoint
        moved = false
        UIView.animate(withDuration: 0.12) { self.transform = CGAffineTransform(scaleX: 0.94, y: 0.94) }
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = trackedTouch, touches.contains(touch) else { return }
        let pt = touch.location(in: window)
        if !moved && hypot(pt.x - downPoint.x, pt.y - downPoint.y) > dragSlop {
            moved = true
            lastPoint = pt
        } else if moved && pt != lastPoint {
            onDrag?(CGSize(width: pt.x - lastPoint.x, height: pt.y - lastPoint.y))
            lastPoint = pt
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = trackedTouch, touches.contains(touch) else { return }
        let wasMoved = moved
        finishTracking(completed: true)
        if !wasMoved {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            onTap?()
        }
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        cancelTracking()
    }

    func cancelTracking() {
        finishTracking(completed: false)
    }

    private func finishTracking(completed: Bool) {
        guard trackedTouch != nil else { return }
        let wasMoved = moved
        trackedTouch = nil
        moved = false
        UIView.animate(withDuration: 0.12) { self.transform = .identity }
        if wasMoved {
            onDragEnded?(completed)
        }
    }
}

/// 1:1 复刻 Android MouseSilhouetteView 的 CoreGraphics 俯视雕塑鼠标轮廓
private final class MouseSilhouetteView: UIView {
    private var leftPressed = false
    private var rightPressed = false
    private var middlePressed = false
    private var wheelActive = false
    private var wheelDir = 0
    private var palmActive = false

    init() {
        super.init(frame: .zero)
        isOpaque = false
        backgroundColor = .clear
        contentMode = .redraw
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    func setButtonPressed(_ button: RemoteMouseInput.Button, pressed: Bool) {
        switch button {
        case .left: leftPressed = pressed
        case .right: rightPressed = pressed
        case .middle: middlePressed = pressed
        }
        setNeedsDisplay()
    }

    func setWheelState(active: Bool, dir: Int) {
        wheelActive = active
        wheelDir = dir
        setNeedsDisplay()
    }

    func setPalmActive(_ active: Bool) {
        palmActive = active
        setNeedsDisplay()
    }

    func resetAll() {
        leftPressed = false
        rightPressed = false
        middlePressed = false
        wheelActive = false
        wheelDir = 0
        palmActive = false
        setNeedsDisplay()
    }

    private static func bodyBezierPath(in rect: CGRect, topRadius: CGFloat, bottomRadius: CGFloat) -> UIBezierPath {
        let rt = min(topRadius, rect.width * 0.5, rect.height * 0.5)
        let rb = min(bottomRadius, rect.width * 0.5, rect.height * 0.5)
        let path = UIBezierPath()
        path.move(to: CGPoint(x: rect.minX + rt, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.maxX - rt, y: rect.minY))
        path.addArc(withCenter: CGPoint(x: rect.maxX - rt, y: rect.minY + rt),
                    radius: rt, startAngle: -.pi * 0.5, endAngle: 0, clockwise: true)
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY - rb))
        path.addArc(withCenter: CGPoint(x: rect.maxX - rb, y: rect.maxY - rb),
                    radius: rb, startAngle: 0, endAngle: .pi * 0.5, clockwise: true)
        path.addLine(to: CGPoint(x: rect.minX + rb, y: rect.maxY))
        path.addArc(withCenter: CGPoint(x: rect.minX + rb, y: rect.maxY - rb),
                    radius: rb, startAngle: .pi * 0.5, endAngle: .pi, clockwise: true)
        path.addLine(to: CGPoint(x: rect.minX, y: rect.minY + rt))
        path.addArc(withCenter: CGPoint(x: rect.minX + rt, y: rect.minY + rt),
                    radius: rt, startAngle: .pi, endAngle: .pi * 1.5, clockwise: true)
        path.close()
        return path
    }

    override func draw(_ rect: CGRect) {
        guard let ctx = UIGraphicsGetCurrentContext(), bounds.width > 0, bounds.height > 0 else { return }
        let w = bounds.width
        let h = bounds.height
        let u = w / 98.0
        let stroke = max(1.0, 1.7 * u)
        let seamStroke = max(0.9, 1.35 * u)
        let inset = stroke * 0.5 + 0.5 * u
        let bodyRect = CGRect(x: inset, y: inset, width: w - inset * 2, height: h - inset * 2)
        let bodyPath = Self.bodyBezierPath(in: bodyRect, topRadius: 36 * u, bottomRadius: 39 * u)

        // 1. 深色毛玻璃竖向渐变机身 (#1B1B20 -> #121215)
        ctx.saveGState()
        ctx.addPath(bodyPath.cgPath)
        ctx.clip()
        if let gradient = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(),
                                     colors: [MousePalette.bodyTop.cgColor, MousePalette.bodyBottom.cgColor] as CFArray,
                                     locations: [0.0, 1.0]) {
            ctx.drawLinearGradient(gradient,
                                   start: CGPoint(x: 0, y: 0),
                                   end: CGPoint(x: 0, y: h),
                                   options: [])
        }
        let seamY = h * 0.53
        let cx = w * 0.5

        // 2. 按键/掌托高亮（裁切在机身路径内）
        if leftPressed {
            ctx.setFillColor(MousePalette.pressHighlight.cgColor)
            ctx.fill(CGRect(x: 0, y: 0, width: cx, height: seamY))
        }
        if rightPressed {
            ctx.setFillColor(MousePalette.pressHighlight.cgColor)
            ctx.fill(CGRect(x: cx, y: 0, width: w - cx, height: seamY))
        }
        if palmActive {
            ctx.setFillColor(MousePalette.palmHighlight.cgColor)
            ctx.fill(CGRect(x: 0, y: seamY, width: w, height: h - seamY))
        }

        // 3. 内部水平/垂直分割细线
        ctx.setStrokeColor(MousePalette.seamStroke.cgColor)
        ctx.setLineWidth(seamStroke)
        ctx.move(to: CGPoint(x: bodyRect.minX, y: seamY))
        ctx.addLine(to: CGPoint(x: bodyRect.maxX, y: seamY))
        ctx.move(to: CGPoint(x: cx, y: bodyRect.minY))
        ctx.addLine(to: CGPoint(x: cx, y: seamY))
        ctx.strokePath()
        ctx.restoreGState()

        // 4. 外描边
        ctx.addPath(bodyPath.cgPath)
        ctx.setStrokeColor(MousePalette.rimStroke.cgColor)
        ctx.setLineWidth(stroke)
        ctx.strokePath()

        // 5. 中央滚轮胶囊槽
        let wheelW = 20 * u
        let wheelH = 36 * u
        let wheelRect = CGRect(x: cx - wheelW * 0.5, y: 9.0 * u, width: wheelW, height: wheelH)
        let wheelPath = UIBezierPath(roundedRect: wheelRect, cornerRadius: wheelW * 0.5)
        ctx.addPath(wheelPath.cgPath)
        ctx.setFillColor((wheelActive ? MousePalette.wheelHighlight : MousePalette.controlFill).cgColor)
        ctx.fillPath()
        ctx.addPath(wheelPath.cgPath)
        ctx.setStrokeColor((wheelActive ? MousePalette.accent : MousePalette.controlStroke).cgColor)
        ctx.setLineWidth(seamStroke)
        ctx.strokePath()

        // 滚轮内上下线性箭头与中心圆点
        ctx.setLineCap(.round)
        ctx.setLineJoin(.round)
        ctx.setLineWidth(max(1.1, 1.55 * u))
        let chevHalfW = 3.2 * u
        let chevH = 3.0 * u

        let upTipY = wheelRect.minY + 6.8 * u
        ctx.setStrokeColor((wheelActive && wheelDir > 0 ? MousePalette.accent : MousePalette.iconMuted).cgColor)
        ctx.move(to: CGPoint(x: cx - chevHalfW, y: upTipY + chevH))
        ctx.addLine(to: CGPoint(x: cx, y: upTipY))
        ctx.addLine(to: CGPoint(x: cx + chevHalfW, y: upTipY + chevH))
        ctx.strokePath()

        let dotR = max(0.9, 1.3 * u)
        ctx.setFillColor(UIColor(white: 1.0, alpha: 0.34).cgColor)
        ctx.fillEllipse(in: CGRect(x: cx - dotR, y: wheelRect.midY - dotR, width: dotR * 2, height: dotR * 2))

        let downTipY = wheelRect.maxY - 6.8 * u
        ctx.setStrokeColor((wheelActive && wheelDir < 0 ? MousePalette.accent : MousePalette.iconMuted).cgColor)
        ctx.move(to: CGPoint(x: cx - chevHalfW, y: downTipY - chevH))
        ctx.addLine(to: CGPoint(x: cx, y: downTipY))
        ctx.addLine(to: CGPoint(x: cx + chevHalfW, y: downTipY - chevH))
        ctx.strokePath()

        // 6. 中央跨骑接缝的 "=" 中键 / 拖动手柄
        let midW = 20 * u
        let midH = 21 * u
        let midRect = CGRect(x: cx - midW * 0.5, y: seamY - midH * 0.5, width: midW, height: midH)
        let midPath = UIBezierPath(roundedRect: midRect, cornerRadius: 7.5 * u)
        ctx.addPath(midPath.cgPath)
        ctx.setFillColor((middlePressed ? MousePalette.accent : MousePalette.controlFill).cgColor)
        ctx.fillPath()
        ctx.addPath(midPath.cgPath)
        ctx.setStrokeColor((middlePressed ? MousePalette.accent : MousePalette.controlStroke).cgColor)
        ctx.setLineWidth(seamStroke)
        ctx.strokePath()

        ctx.setLineWidth(max(1.1, 1.65 * u))
        ctx.setStrokeColor((middlePressed ? UIColor.white : MousePalette.iconPrimary).cgColor)
        let eqHalfW = 3.5 * u
        let eqGap = 1.9 * u
        ctx.move(to: CGPoint(x: cx - eqHalfW, y: seamY - eqGap))
        ctx.addLine(to: CGPoint(x: cx + eqHalfW, y: seamY - eqGap))
        ctx.move(to: CGPoint(x: cx - eqHalfW, y: seamY + eqGap))
        ctx.addLine(to: CGPoint(x: cx + eqHalfW, y: seamY + eqGap))
        ctx.strokePath()
    }
}

/// 左/右键热区：4pt 防抖死区避免单击/双击误漂移，拖过死区平滑按住拖动
private final class PrimaryMousePlate: UIView {
    private let button: RemoteMouseInput.Button
    private let input: RemoteMouseInput
    var onStateChange: ((Bool) -> Void)?

    private var trackedTouch: UITouch?
    private var downPoint = CGPoint.zero
    private var lastPoint = CGPoint.zero
    private var dragUnlocked = false
    private let deadzone: CGFloat = 4.0

    init(button: RemoteMouseInput.Button, input: RemoteMouseInput) {
        self.button = button
        self.input = input
        super.init(frame: .zero)
        isMultipleTouchEnabled = false
        isAccessibilityElement = true
        accessibilityTraits = [.button]
        accessibilityLabel = button == .left ? NSLocalizedString("鼠标左键", comment: "") : NSLocalizedString("鼠标右键", comment: "")
        accessibilityHint = NSLocalizedString("按住并拖动，可滑出按键范围，松开结束拖拽", comment: "")
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard trackedTouch == nil, let touch = touches.first else { return }
        trackedTouch = touch
        downPoint = touch.location(in: window)
        lastPoint = downPoint
        dragUnlocked = false
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        onStateChange?(true)
        input.setVirtualButton(button, down: true)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = trackedTouch, touches.contains(touch) else { return }
        let pt = touch.location(in: window)
        if !dragUnlocked {
            let dist = hypot(pt.x - downPoint.x, pt.y - downPoint.y)
            guard dist >= deadzone else { return }
            dragUnlocked = true
            let ratio = max(0, (dist - deadzone) / max(0.001, dist))
            input.moveVirtualPointer(by: CGSize(width: (pt.x - downPoint.x) * ratio,
                                                height: (pt.y - downPoint.y) * ratio),
                                     ballistic: false)
            lastPoint = pt
        } else if pt != lastPoint {
            input.moveVirtualPointer(by: CGSize(width: pt.x - lastPoint.x, height: pt.y - lastPoint.y),
                                     ballistic: false)
            lastPoint = pt
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = trackedTouch, touches.contains(touch) else { return }
        cancelTracking()
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        cancelTracking()
    }

    func cancelTracking() {
        guard trackedTouch != nil else { return }
        trackedTouch = nil
        dragUnlocked = false
        onStateChange?(false)
        input.setVirtualButton(button, down: false)
    }

    override func accessibilityActivate() -> Bool {
        guard trackedTouch == nil else { return false }
        input.setVirtualButton(button, down: true)
        input.setVirtualButton(button, down: false)
        return true
    }
}

/// 掌托热区：联动移动虚拟鼠标（followsPointer 下同步移指针，自由模式移小鼠位置）
private final class CoupledPalmZone: UIView {
    var onDrag: ((CGSize) -> Void)?
    var onDragEnded: ((Bool) -> Void)?
    var onActiveChange: ((Bool) -> Void)?
    private var trackedTouch: UITouch?
    private var lastPoint = CGPoint.zero

    init() {
        super.init(frame: .zero)
        isMultipleTouchEnabled = false
        isAccessibilityElement = true
        accessibilityLabel = NSLocalizedString("拖动虚拟鼠标", comment: "")
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard trackedTouch == nil, let touch = touches.first else { return }
        trackedTouch = touch
        lastPoint = touch.location(in: window)
        onActiveChange?(true)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = trackedTouch, touches.contains(touch) else { return }
        let pt = touch.location(in: window)
        if pt != lastPoint {
            onDrag?(CGSize(width: pt.x - lastPoint.x, height: pt.y - lastPoint.y))
            lastPoint = pt
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = trackedTouch, touches.contains(touch) else { return }
        finishTracking(completed: true)
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        cancelTracking()
    }

    func cancelTracking() {
        finishTracking(completed: false)
    }

    private func finishTracking(completed: Bool) {
        guard trackedTouch != nil else { return }
        trackedTouch = nil
        onActiveChange?(false)
        onDragEnded?(completed)
    }
}

/// 滚轮热区：轻点上半向上滚、下半向下滚；上下滑动连续滚轮 + 触感反馈
private final class ScrollWheelZone: UIView {
    private let input: RemoteMouseInput
    var onWheelChange: ((Bool, Int) -> Void)?

    private let step: CGFloat = 10.0
    private var trackedTouch: UITouch?
    private var downPoint = CGPoint.zero
    private var lastPoint = CGPoint.zero
    private var downLocalY: CGFloat = 0
    private var remainder: CGFloat = 0
    private var swiped = false
    private let selectionFeedback = UISelectionFeedbackGenerator()

    init(input: RemoteMouseInput) {
        self.input = input
        super.init(frame: .zero)
        isMultipleTouchEnabled = false
        isAccessibilityElement = true
        accessibilityTraits = [.button, .adjustable]
        accessibilityLabel = NSLocalizedString("鼠标滚轮", comment: "")
        accessibilityHint = NSLocalizedString("轻点滚动，上下滑动连续滚轮", comment: "")
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard trackedTouch == nil, let touch = touches.first else { return }
        trackedTouch = touch
        downPoint = touch.location(in: window)
        lastPoint = downPoint
        downLocalY = touch.location(in: self).y
        remainder = 0
        swiped = false
        selectionFeedback.prepare()
        onWheelChange?(true, downLocalY < bounds.height * 0.5 ? 1 : -1)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = trackedTouch, touches.contains(touch) else { return }
        let pt = touch.location(in: window)
        let dy = pt.y - lastPoint.y
        lastPoint = pt
        if abs(pt.y - downPoint.y) > 5.0 { swiped = true }
        remainder += dy
        let ticks = Int(remainder / step)
        if ticks != 0 {
            swiped = true
            let dir = ticks > 0 ? -1 : 1
            onWheelChange?(true, dir)
            for _ in 0..<min(abs(ticks), 32) {
                input.scroll(dir)
            }
            selectionFeedback.selectionChanged()
            remainder -= CGFloat(ticks) * step
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = trackedTouch, touches.contains(touch) else { return }
        let shouldTap = !swiped
        let dir = downLocalY < bounds.height * 0.5 ? 1 : -1
        cancelTracking()
        if shouldTap {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            input.scroll(dir)
        }
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        cancelTracking()
    }

    func cancelTracking() {
        guard trackedTouch != nil else { return }
        trackedTouch = nil
        remainder = 0
        swiped = false
        onWheelChange?(false, 0)
    }

    override func accessibilityIncrement() { input.scroll(-1) }
    override func accessibilityDecrement() { input.scroll(1) }
}

/// 中键 "=" 热区：轻点单击中键，拖过 4pt 死区转为平滑移动（避免触发浏览器中键自动滚屏）
private final class MiddleGripZone: UIView {
    private let input: RemoteMouseInput
    var onDrag: ((CGSize) -> Void)?
    var onDragEnded: ((Bool) -> Void)?
    var onStateChange: ((Bool, Bool) -> Void)?

    private var trackedTouch: UITouch?
    private var downPoint = CGPoint.zero
    private var lastPoint = CGPoint.zero
    private var movedGrip = false
    private let deadzone: CGFloat = 4.0

    init(input: RemoteMouseInput) {
        self.input = input
        super.init(frame: .zero)
        isMultipleTouchEnabled = false
        isAccessibilityElement = true
        accessibilityTraits = [.button]
        accessibilityLabel = NSLocalizedString("鼠标中键", comment: "")
        accessibilityHint = NSLocalizedString("轻触点击中键，按住拖动移动光标", comment: "")
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard trackedTouch == nil, let touch = touches.first else { return }
        trackedTouch = touch
        downPoint = touch.location(in: window)
        lastPoint = downPoint
        movedGrip = false
        onStateChange?(true, false)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = trackedTouch, touches.contains(touch) else { return }
        let pt = touch.location(in: window)
        if !movedGrip {
            let dist = hypot(pt.x - downPoint.x, pt.y - downPoint.y)
            guard dist >= deadzone else { return }
            movedGrip = true
            onStateChange?(false, true)
            let ratio = max(0, (dist - deadzone) / max(0.001, dist))
            onDrag?(CGSize(width: (pt.x - downPoint.x) * ratio, height: (pt.y - downPoint.y) * ratio))
            lastPoint = pt
        } else if pt != lastPoint {
            onDrag?(CGSize(width: pt.x - lastPoint.x, height: pt.y - lastPoint.y))
            lastPoint = pt
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = trackedTouch, touches.contains(touch) else { return }
        let tapMiddle = !movedGrip
        let wasMoved = movedGrip
        trackedTouch = nil
        movedGrip = false
        onStateChange?(false, false)
        if tapMiddle {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            input.setVirtualButton(.middle, down: true)
            input.setVirtualButton(.middle, down: false)
        } else if wasMoved {
            onDragEnded?(true)
        }
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        cancelTracking()
    }

    func cancelTracking() {
        guard trackedTouch != nil else { return }
        let wasMoved = movedGrip
        trackedTouch = nil
        movedGrip = false
        onStateChange?(false, false)
        if wasMoved {
            onDragEnded?(false)
        }
    }

    override func accessibilityActivate() -> Bool {
        guard trackedTouch == nil else { return false }
        input.setVirtualButton(.middle, down: true)
        input.setVirtualButton(.middle, down: false)
        return true
    }
}
