import Foundation
import Combine

extension CGPoint {
    func clamped(to bounds: CGRect) -> CGPoint {
        CGPoint(x: min(max(x, bounds.minX), bounds.maxX),
                y: min(max(y, bounds.minY), bounds.maxY))
    }
}

/// Shared by the video surface and the virtual buttons. Coordinates always
/// use normalized desktop coordinates.
@MainActor final class RemoteMouseInput: ObservableObject {
    nonisolated static let desktopBounds = CGRect(x: 0, y: 0, width: 1, height: 1)
    private var virtualPointerBounds = desktopBounds
    @Published private var placedVirtualPointer: CGPoint?
    private var initialVirtualPointer: CGPoint?
    var virtualPointer: CGPoint? {
        get { touchSurface?.fixedPointerTarget ?? placedVirtualPointer ?? initialVirtualPointer }
        set { placedVirtualPointer = newValue }
    }
    @Published var showsHardwareCursor = false
    var send: ((Float, Float, Int, Int) -> Void)?
    weak var touchSurface: RemoteTouchSurface?
    weak var floatingKeymap: FloatingKeymapHostView?
    var didCancel: (() -> Void)?
    var viewportSize = CGSize(width: 0, height: 0)
    var pointerSensitivity: Double = PointerBallistics.defaultSensitivity
    var pointerAcceleration: Bool = PointerBallistics.defaultAcceleration
    private var pointerSpeedTracker = PointerSpeedTracker()
    var lastPrimaryInput: CGPoint?
    private(set) var x: Float = 0.5
    private(set) var y: Float = 0.5
    private(set) var revision: UInt64 = 0
    private var gestureLeft = false
    enum Button: Int { case left = 1, right = 2, middle = 4 }
    private var virtualButtons = 0
    private(set) var hardwareButtons: Int = 0
    private var buttons: Int {
        hardwareButtons | virtualButtons | (gestureLeft ? 1 : 0)
    }

    private func sendChanges(from previous: Int) {
        let changed = previous ^ buttons
        if changed & buttons & 1 != 0 {
            lastPrimaryInput = CGPoint(x: CGFloat(x), y: CGFloat(y))
        }
        for index in 0..<3 {
            let bit = 1 << index
            if changed & bit != 0 { emit(index * 2 + (buttons & bit != 0 ? 1 : 2)) }
        }
    }

    func setHardwareButtons(_ mask: Int) {
        let previous = buttons
        hardwareButtons = mask & 7
        sendChanges(from: previous)
    }

    var hasVirtualButton: Bool { virtualButtons != 0 }

    func position(x: Float, y: Float) {
        self.x = min(max(x, 0), 1)
        self.y = min(max(y, 0), 1)
    }

    func aimVirtualPointer() {
        guard let point = virtualPointer else { return }
        if showsHardwareCursor { showsHardwareCursor = false }
        position(x: Float(point.x), y: Float(point.y))
    }

    func setVirtualPointerBounds(_ bounds: CGRect, initial: CGPoint) {
        virtualPointerBounds = bounds
        initialVirtualPointer = initial.clamped(to: bounds)
        if let placedVirtualPointer {
            let point = placedVirtualPointer.clamped(to: bounds)
            if point != placedVirtualPointer { virtualPointer = point }
        }
    }

    /// 重置间接指针速度 EMA，避免快速甩动后的微调残留误加速。
    func resetPointerSpeed() {
        pointerSpeedTracker.reset()
    }

    /// 对间接滑动增量应用速度追踪与加速度增益。
    func applyPointerBallistics(to delta: CGSize) -> CGSize {
        let distance = hypot(Double(delta.width), Double(delta.height))
        let speed = pointerSpeedTracker.update(distanceDp: distance,
                                               at: ProcessInfo.processInfo.systemUptime)
        let gain = PointerBallistics.effectiveMultiplierForSpeed(
            speed, sensitivity: pointerSensitivity, acceleration: pointerAcceleration)
        return CGSize(width: Double(delta.width) * gain, height: Double(delta.height) * gain)
    }

    /// 移动虚拟指针。`ballistic` 仅用于间接滑动（触控板式划屏）增量；
    /// 刚性鼠标机身拖动必须传 false，保持 1:1 跟随手感。
    func moveVirtualPointer(by delta: CGSize, sendMove: Bool = true, ballistic: Bool = true) {
        var effective = delta
        if ballistic {
            effective = applyPointerBallistics(to: delta)
        } else {
            resetPointerSpeed()
        }
        if let surface = touchSurface, surface.fixedMousePointer {
            surface.panFromFixedPointer(effective)
        } else {
            guard let point = virtualPointer, viewportSize.width > 0, viewportSize.height > 0 else { return }
            let target = CGPoint(x: point.x + effective.width / viewportSize.width,
                                 y: point.y + effective.height / viewportSize.height).clamped(to: virtualPointerBounds)
            virtualPointer = target
            touchSurface?.panForVirtualPointer(from: point, to: target)
        }
        aimVirtualPointer()
        if sendMove { emit(0) }
    }

    func setGestureLeft(_ down: Bool) {
        // Don't start a second drag over a virtual button. Existing drags keep ownership.
        guard !(down && hasVirtualButton), gestureLeft != down else { return }
        let previous = buttons
        gestureLeft = down
        sendChanges(from: previous)
    }

    func setVirtualButton(_ button: Button, down: Bool) {
        let bit = button.rawValue
        guard (virtualButtons & bit != 0) != down else { return }
        if down { revision &+= 1 }
        aimVirtualPointer()
        // 手势左键与虚拟键所有权保持独立，聚合前后只计算一次按钮差集，避免打断正在进行的左键拖拽（修 F15）。
        let previous = buttons
        if down { virtualButtons |= bit } else { virtualButtons &= ~bit }
        sendChanges(from: previous)
    }

    func clickRight() {
        guard buttons & 2 == 0 else { return }
        emit(3)
        emit(4)
    }

    func scroll(_ direction: Int) {
        guard direction != 0 else { return }
        aimVirtualPointer()
        emit(0)
        emit(7, wheel: direction > 0 ? 1 : -1)
    }

    @MainActor func releaseAll() {
        resetPointerSpeed()
        floatingKeymap?.releaseAllInputs()
        setHardwareButtons(0)
        setGestureLeft(false)
        setVirtualButton(.left, down: false)
        setVirtualButton(.right, down: false)
        setVirtualButton(.middle, down: false)
        revision &+= 1
        touchSurface?.cancelInput()
        didCancel?()
    }

    private func emit(_ flag: Int, wheel: Int = 0) { send?(x, y, flag, wheel) }
}
