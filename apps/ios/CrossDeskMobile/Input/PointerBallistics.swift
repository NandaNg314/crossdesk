import CoreGraphics
import Foundation

/// 与 Android `PointerBallistics.java` 1:1 对齐的确定性指针弹道：
/// 灵敏度 0.25...2.00（默认 1.00，滑块步进 5%）、三级 EMA 速度自适应加速
/// （慢速精细 0.72x..0.96x、巡航 0.96x..1.42x、快甩 1.42x..1.95x）。
/// 仅作用于间接滑动（触控板式划屏）；刚性鼠标体拖动保持 1:1 跟随。
enum PointerBallistics {
    static let minSensitivity: Double = 0.25
    static let maxSensitivity: Double = 2.00
    static let defaultSensitivity: Double = 1.00
    static let sliderMinPercent = 25
    static let sliderStepPercent = 5
    static let sliderMaxProgress = 35 // 25% .. 200%
    static let sliderDefaultProgress = 15

    // Base physical trackpad ratio at 100% user sensitivity.
    static let trackpadBaseRatio: Double = 0.80
    static let defaultAcceleration = true

    static let minDtMs: Double = 8
    static let maxDtMs: Double = 50
    static let fallbackDtMs: Double = 16
    static let speedEmaAlpha: Double = 0.42

    private static let slowSpeedDpPerMs: Double = 0.22
    private static let cruiseSpeedDpPerMs: Double = 0.85
    private static let fastSpeedDpPerMs: Double = 2.15
    private static let minAccelGain: Double = 0.72
    private static let kneeAccelGain: Double = 0.96
    private static let cruiseAccelGain: Double = 1.42
    private static let maxAccelGain: Double = 1.95

    static func clampSensitivity(_ value: Double) -> Double {
        guard value.isFinite else { return defaultSensitivity }
        return max(minSensitivity, min(maxSensitivity, value))
    }

    static func sensitivityPercent(_ value: Double) -> Int {
        Int((clampSensitivity(value) * 100).rounded())
    }

    static func clampDtMs(_ dtMs: Double) -> Double {
        guard dtMs.isFinite, dtMs > 0 else { return fallbackDtMs }
        return max(minDtMs, min(maxDtMs, dtMs))
    }

    /// EMA 速度平滑：距离为 0 时自然衰减，首帧直接采用瞬时速度。
    static func smoothSpeedDpPerMs(previous: Double, distanceDp: Double, dtMs: Double) -> Double {
        guard distanceDp.isFinite, distanceDp > 0 else {
            return previous.isFinite ? previous * (1 - speedEmaAlpha) : 0
        }
        let instant = distanceDp / clampDtMs(dtMs)
        guard previous.isFinite, previous > 0 else { return instant }
        return speedEmaAlpha * instant + (1 - speedEmaAlpha) * previous
    }

    /// 三级速度自适应增益：
    /// - 0 .. 0.22 dp/ms：0.72x..0.96x（慢速精细操作）
    /// - 0.22 .. 0.85 dp/ms：Hermite 平滑 0.96x..1.42x（约 0.52 dp/ms 处精确 1.0x）
    /// - 0.85 .. 2.15 dp/ms：Hermite 平滑 1.42x..1.95x（快甩跨屏）
    static func accelerationGainFromSpeed(_ speedDpPerMs: Double) -> Double {
        guard speedDpPerMs.isFinite, speedDpPerMs > 0 else { return minAccelGain }
        if speedDpPerMs <= slowSpeedDpPerMs {
            return minAccelGain + (speedDpPerMs / slowSpeedDpPerMs) * (kneeAccelGain - minAccelGain)
        }
        if speedDpPerMs <= cruiseSpeedDpPerMs {
            let t = (speedDpPerMs - slowSpeedDpPerMs) / (cruiseSpeedDpPerMs - slowSpeedDpPerMs)
            let smooth = t * t * (3 - 2 * t)
            return kneeAccelGain + smooth * (cruiseAccelGain - kneeAccelGain)
        }
        if speedDpPerMs >= fastSpeedDpPerMs {
            return maxAccelGain
        }
        let t = (speedDpPerMs - cruiseSpeedDpPerMs) / (fastSpeedDpPerMs - cruiseSpeedDpPerMs)
        let smooth = t * t * (3 - 2 * t)
        return cruiseAccelGain + smooth * (maxAccelGain - cruiseAccelGain)
    }

    /// 刚性拖动虚拟鼠标机身时恒为 1.0x，绝不叠加加速。
    static func palmDragMultiplier(speedDpPerMs: Double, sensitivity: Double, acceleration: Bool) -> Double {
        1.0
    }

    static func accelerationGain(distanceDp: Double, dtMs: Double) -> Double {
        guard distanceDp.isFinite, distanceDp > 0 else { return minAccelGain }
        return accelerationGainFromSpeed(distanceDp / clampDtMs(dtMs))
    }

    static func effectiveMultiplierForSpeed(_ speedDpPerMs: Double,
                                            sensitivity: Double,
                                            acceleration: Bool) -> Double {
        let base = trackpadBaseRatio * clampSensitivity(sensitivity)
        guard acceleration else { return base }
        return base * accelerationGainFromSpeed(speedDpPerMs)
    }

    static func effectiveMultiplier(dx: Double, dy: Double, density: Double, dtMs: Double,
                                    sensitivity: Double, acceleration: Bool) -> Double {
        let safeDensity = density > 0 && density.isFinite ? density : 1
        let distDp = hypot(dx, dy) / safeDensity
        let speed = distDp > 0 ? distDp / clampDtMs(dtMs) : 0
        return effectiveMultiplierForSpeed(speed, sensitivity: sensitivity, acceleration: acceleration)
    }

    static func scaleDelta(_ delta: CGSize, density: Double = 1, dtMs: Double,
                           sensitivity: Double, acceleration: Bool) -> CGSize {
        let dx = Double(delta.width)
        let dy = Double(delta.height)
        guard dx.isFinite, dy.isFinite else { return .zero }
        let multiplier = effectiveMultiplier(dx: dx, dy: dy, density: density, dtMs: dtMs,
                                             sensitivity: sensitivity, acceleration: acceleration)
        return CGSize(width: dx * multiplier, height: dy * multiplier)
    }

    static func scaleDeltaX(dxPx: Double, dyPx: Double, density: Double, dtMs: Double,
                            sensitivity: Double, acceleration: Bool) -> Double {
        guard dxPx.isFinite, dyPx.isFinite else { return 0 }
        return dxPx * effectiveMultiplier(dx: dxPx, dy: dyPx, density: density, dtMs: dtMs,
                                          sensitivity: sensitivity, acceleration: acceleration)
    }

    static func scaleDeltaY(dxPx: Double, dyPx: Double, density: Double, dtMs: Double,
                            sensitivity: Double, acceleration: Bool) -> Double {
        guard dxPx.isFinite, dyPx.isFinite else { return 0 }
        return dyPx * effectiveMultiplier(dx: dxPx, dy: dyPx, density: density, dtMs: dtMs,
                                          sensitivity: sensitivity, acceleration: acceleration)
    }
}

/// 跨事件维护 EMA 平滑速度，供间接滑动增量使用。
struct PointerSpeedTracker {
    private(set) var smoothedSpeedDpPerMs: Double = 0
    private var lastUpdate: TimeInterval?

    mutating func reset() {
        smoothedSpeedDpPerMs = 0
        lastUpdate = nil
    }

    /// 返回平滑后的速度（dp/ms）。时间戳缺省或间隔异常时回落到 16ms。
    mutating func update(distanceDp: Double, at time: TimeInterval) -> Double {
        let dtMs: Double
        if let lastUpdate, time > lastUpdate {
            dtMs = (time - lastUpdate) * 1000
        } else {
            dtMs = PointerBallistics.fallbackDtMs
        }
        lastUpdate = time
        let speed = PointerBallistics.smoothSpeedDpPerMs(
            previous: smoothedSpeedDpPerMs, distanceDp: distanceDp, dtMs: dtMs)
        smoothedSpeedDpPerMs = speed
        return speed
    }
}
