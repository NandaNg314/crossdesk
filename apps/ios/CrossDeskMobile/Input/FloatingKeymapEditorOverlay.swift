import Foundation
import SwiftUI
import UIKit

/// 与运行时悬浮按键层一致的尺寸/自适应缩放算法，保证编辑器 1:1 所见即所得。
enum FloatingKeymapLayoutMetrics {
    static func effectiveBaseDp(_ w: FloatingKeymapWidget, scale: CGFloat) -> CGFloat {
        max(24, min(88, (CGFloat(w.sizeDp) * scale).rounded()))
    }

    static func size(for w: FloatingKeymapWidget, scale: CGFloat, height: CGFloat) -> CGSize {
        let base = effectiveBaseDp(w, scale: scale)
        if w.widgetType == .SCROLL_WHEEL {
            let width = max(20, (base * 0.84).rounded())
            let h = min((base * 1.95).rounded(), height > 0 ? height * 0.55 : base * 1.95)
            return CGSize(width: width, height: max(1, h))
        }
        return CGSize(width: base, height: base)
    }

    static func fitScale(widgets: [FloatingKeymapWidget], in size: CGSize, globalScale: Double) -> CGFloat {
        var scale = CGFloat(globalScale)
        guard size.width > 0, size.height > 0, !widgets.isEmpty else { return scale }
        let shortSide = min(size.width, size.height)
        if shortSide < 360 { scale *= max(0.45, shortSide / 360) }
        let margin: CGFloat = 6
        let gap: CGFloat = 2
        for _ in 0..<18 {
            var frames: [CGRect] = []
            var fits = true
            for w in widgets {
                let sz = Self.size(for: w, scale: scale, height: size.height)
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
}

/// 悬浮按键自动整理算法（与安卓端 FloatingKeymapLayoutOrganizer 100% 同构）。
/// 包含两阶段行列聚类对齐、邻近等间距微调、同族大小统一以及安全边界/碰撞防重叠。
enum FloatingKeymapLayoutOrganizer {
    enum SizeGroup {
        case standardButton
        case scrollWheel
    }

    private struct LayoutItem {
        let index: Int
        var cx: CGFloat
        var cy: CGFloat
        var width: CGFloat
        var height: CGFloat
        let group: SizeGroup
    }

    private static let safeMargin: CGFloat = 6
    private static let minOverlapGap: CGFloat = 4
    private static let maxOverlapRounds = 12
    private static let minSpacingGap: CGFloat = 6
    private static let gridSnapStep: CGFloat = 8

    static func sizeGroup(for widget: FloatingKeymapWidget) -> SizeGroup {
        widget.widgetType == .SCROLL_WHEEL ? .scrollWheel : .standardButton
    }

    private static func makeItems(from widgets: [FloatingKeymapWidget],
                                  canvasSize: CGSize,
                                  globalScale: Double) -> [LayoutItem] {
        let scale = FloatingKeymapLayoutMetrics.fitScale(
            widgets: widgets, in: canvasSize, globalScale: globalScale)
        var items: [LayoutItem] = []
        items.reserveCapacity(widgets.count)
        for (idx, w) in widgets.enumerated() {
            let sz = FloatingKeymapLayoutMetrics.size(for: w, scale: scale, height: canvasSize.height)
            let cx = CGFloat(w.normX) * canvasSize.width
            let cy = CGFloat(w.normY) * canvasSize.height
            items.append(LayoutItem(
                index: idx,
                cx: cx,
                cy: cy,
                width: sz.width,
                height: sz.height,
                group: sizeGroup(for: w)
            ))
        }
        clampToSafeBounds(&items, canvasSize: canvasSize)
        return items
    }

    private static func clampToSafeBounds(_ items: inout [LayoutItem], canvasSize: CGSize) {
        guard canvasSize.width > 0, canvasSize.height > 0 else { return }
        for i in items.indices {
            let minX = safeMargin + items[i].width / 2
            let maxX = canvasSize.width - safeMargin - items[i].width / 2
            if minX <= maxX {
                items[i].cx = min(max(items[i].cx, minX), maxX)
            } else {
                items[i].cx = canvasSize.width / 2
            }
            let minY = safeMargin + items[i].height / 2
            let maxY = canvasSize.height - safeMargin - items[i].height / 2
            if minY <= maxY {
                items[i].cy = min(max(items[i].cy, minY), maxY)
            } else {
                items[i].cy = canvasSize.height / 2
            }
        }
    }

    private static func resolveOverlaps(_ items: inout [LayoutItem], canvasSize: CGSize) {
        guard items.count >= 2, canvasSize.width > 0, canvasSize.height > 0 else { return }
        for _ in 0..<maxOverlapRounds {
            var moved = false
            for i in 0..<items.count {
                for j in (i + 1)..<items.count {
                    let dx = items[j].cx - items[i].cx
                    let dy = items[j].cy - items[i].cy
                    let needX = (items[i].width + items[j].width) / 2 + minOverlapGap
                    let needY = (items[i].height + items[j].height) / 2 + minOverlapGap
                    let overlapX = needX - abs(dx)
                    let overlapY = needY - abs(dy)
                    guard overlapX > 0.01, overlapY > 0.01 else { continue }
                    moved = true
                    if overlapX <= overlapY {
                        let sign: CGFloat = dx < 0 ? -1 : 1
                        let push = overlapX / 2
                        items[i].cx -= sign * push
                        items[j].cx += sign * push
                    } else {
                        let sign: CGFloat = dy < 0 ? -1 : 1
                        let push = overlapY / 2
                        items[i].cy -= sign * push
                        items[j].cy += sign * push
                    }
                }
            }
            clampToSafeBounds(&items, canvasSize: canvasSize)
            if !moved { break }
        }
    }

    private static func median(_ values: [CGFloat]) -> CGFloat {
        let sorted = values.sorted()
        let mid = sorted.count / 2
        if sorted.count.isMultiple(of: 2) {
            return (sorted[mid - 1] + sorted[mid]) / 2
        }
        return sorted[mid]
    }

    /// 相对于画布中线 center 按 8pt 吸附，保证中线两侧对称整齐。
    private static func snapRelativeToCenter(_ value: CGFloat, center: CGFloat) -> CGFloat {
        center + (((value - center) / gridSnapStep).rounded() * gridSnapStep)
    }

    private static func roundNorm(_ value: CGFloat, range: ClosedRange<Double>) -> Double {
        let rounded = (Double(value) * 10_000).rounded() / 10_000
        return min(max(rounded, range.lowerBound), range.upperBound)
    }

    private static func applyPositions(_ items: [LayoutItem],
                                       to widgets: inout [FloatingKeymapWidget],
                                       canvasSize: CGSize) -> Int {
        guard canvasSize.width > 0, canvasSize.height > 0 else { return 0 }
        var changed = 0
        for item in items {
            let nextX = roundNorm(item.cx / canvasSize.width, range: 0.04...0.96)
            let nextY = roundNorm(item.cy / canvasSize.height, range: 0.06...0.94)
            let old = widgets[item.index]
            if abs(nextX - old.normX) > 0.00005 || abs(nextY - old.normY) > 0.00005 {
                widgets[item.index].normX = nextX
                widgets[item.index].normY = nextY
                changed += 1
            }
        }
        return changed
    }

    /// 一维聚类对齐（isRow == true 为按 Y 聚合行并微调 X 间距，反之对称处理列）。
    private static func alignAxis(_ items: inout [LayoutItem], canvasSize: CGSize, isRow: Bool) {
        let sortedIndices = items.indices.sorted {
            let lhs = isRow ? items[$0].cy : items[$0].cx
            let rhs = isRow ? items[$1].cy : items[$1].cx
            return lhs < rhs
        }
        var clusters: [[Int]] = []
        for itemIdx in sortedIndices {
            let item = items[itemIdx]
            let pos = isRow ? item.cy : item.cx
            let size = isRow ? item.height : item.width
            if var last = clusters.last {
                let clusterPositions = last.map { isRow ? items[$0].cy : items[$0].cx }
                let clusterSizes = last.map { isRow ? items[$0].height : items[$0].width }
                let minSpan = min(clusterSizes.min() ?? size, size)
                let tol = max(14, 0.55 * minSpan)
                let anchor = clusterPositions.reduce(0, +) / CGFloat(clusterPositions.count)
                let hasScrollWheel = item.group == .scrollWheel || last.contains { items[$0].group == .scrollWheel }
                let allowedDelta = hasScrollWheel ? 0.35 * minSpan : tol
                let nextMin = min(clusterPositions.min() ?? pos, pos)
                let nextMax = max(clusterPositions.max() ?? pos, pos)
                if abs(pos - anchor) <= allowedDelta && (nextMax - nextMin) <= 1.35 * tol {
                    last.append(itemIdx)
                    clusters[clusters.count - 1] = last
                    continue
                }
            }
            clusters.append([itemIdx])
        }

        let halfCenter = (isRow ? canvasSize.height : canvasSize.width) / 2
        for cluster in clusters where cluster.count >= 2 {
            let positions = cluster.map { isRow ? items[$0].cy : items[$0].cx }
            let aligned = snapRelativeToCenter(median(positions), center: halfCenter)
            for idx in cluster {
                if isRow { items[idx].cy = aligned } else { items[idx].cx = aligned }
            }

            // 邻近 >= 3 连续子组首尾锚定等间距微调（净距 >= 6pt）。
            let ordered = cluster.sorted {
                let lhs = isRow ? items[$0].cx : items[$0].cy
                let rhs = isRow ? items[$1].cx : items[$1].cy
                return lhs < rhs
            }
            var subRun: [Int] = []
            var runs: [[Int]] = []
            for idx in ordered {
                if let prevIdx = subRun.last {
                    let prev = items[prevIdx]
                    let cur = items[idx]
                    let prevSize = isRow ? prev.width : prev.height
                    let curSize = isRow ? cur.width : cur.height
                    let prevEnd = (isRow ? prev.cx : prev.cy) + prevSize / 2
                    let curStart = (isRow ? cur.cx : cur.cy) - curSize / 2
                    let avgSize = (prevSize + curSize) / 2
                    let maxRunGap = max(28, 0.9 * avgSize)
                    if curStart - prevEnd <= maxRunGap {
                        subRun.append(idx)
                    } else {
                        runs.append(subRun)
                        subRun = [idx]
                    }
                } else {
                    subRun = [idx]
                }
            }
            if !subRun.isEmpty { runs.append(subRun) }

            for run in runs where run.count >= 3 {
                let first = items[run[0]]
                let last = items[run[run.count - 1]]
                let firstEnd = (isRow ? first.cx : first.cy) + (isRow ? first.width : first.height) / 2
                let lastStart = (isRow ? last.cx : last.cy) - (isRow ? last.width : last.height) / 2
                let innerWidth = run.dropFirst().dropLast().reduce(CGFloat(0)) {
                    $0 + (isRow ? items[$1].width : items[$1].height)
                }
                let gap = (lastStart - firstEnd - innerWidth) / CGFloat(run.count - 1)
                guard gap >= minSpacingGap else { continue }
                var cursor = firstEnd + gap
                for idx in run.dropFirst().dropLast() {
                    let span = isRow ? items[idx].width : items[idx].height
                    let center = cursor + span / 2
                    if isRow { items[idx].cx = center } else { items[idx].cy = center }
                    cursor += span + gap
                }
            }
        }
    }

    static func autoAlign(_ widgets: inout [FloatingKeymapWidget],
                          canvasSize: CGSize,
                          globalScale: CGFloat) -> Int {
        guard widgets.count >= 2, canvasSize.width > 0, canvasSize.height > 0 else { return 0 }
        var items = makeItems(from: widgets, canvasSize: canvasSize, globalScale: Double(globalScale))
        alignAxis(&items, canvasSize: canvasSize, isRow: true)
        alignAxis(&items, canvasSize: canvasSize, isRow: false)
        clampToSafeBounds(&items, canvasSize: canvasSize)
        resolveOverlaps(&items, canvasSize: canvasSize)
        return applyPositions(items, to: &widgets, canvasSize: canvasSize)
    }

    /// 众数优先，出现次数并列时取中位数，并按偶数圆整钳制到 [36, 88]。
    private static func targetGroupSize(_ sizes: [Int]) -> Int {
        guard !sizes.isEmpty else { return 48 }
        var freq: [Int: Int] = [:]
        for s in sizes { freq[s, default: 0] += 1 }
        let maxCount = freq.values.max() ?? 1
        let modes = freq.filter { $0.value == maxCount }.map(\.key)
        let raw: Double
        if modes.count == 1, maxCount >= 2 {
            raw = Double(modes[0])
        } else {
            let sorted = sizes.sorted()
            let mid = sorted.count / 2
            raw = sorted.count.isMultiple(of: 2)
                ? Double(sorted[mid - 1] + sorted[mid]) / 2.0
                : Double(sorted[mid])
        }
        let even = Int((raw / 2.0).rounded()) * 2
        return min(max(even, 36), 88)
    }

    static func unifySizes(_ widgets: inout [FloatingKeymapWidget],
                           selectedId: String?,
                           canvasSize: CGSize,
                           globalScale: CGFloat) -> Int {
        guard widgets.count >= 2 else { return 0 }
        var changed = 0

        if let selectedId, let sel = widgets.first(where: { $0.id == selectedId }) {
            let selGroup = sizeGroup(for: sel)
            let sameIndices = widgets.indices.filter { sizeGroup(for: widgets[$0]) == selGroup }
            if sameIndices.count >= 2 {
                let target = min(max(sel.sizeDp, 36), 88)
                for idx in sameIndices where widgets[idx].sizeDp != target {
                    widgets[idx].sizeDp = target
                    changed += 1
                }
            } else {
                // 单控件族回退为统一标准按钮族（>= 2 个时）。
                let stdIndices = widgets.indices.filter { sizeGroup(for: widgets[$0]) == .standardButton }
                if stdIndices.count >= 2 {
                    let target = targetGroupSize(stdIndices.map { widgets[$0].sizeDp })
                    for idx in stdIndices where widgets[idx].sizeDp != target {
                        widgets[idx].sizeDp = target
                        changed += 1
                    }
                }
            }
        } else {
            for group in [SizeGroup.standardButton, .scrollWheel] {
                let indices = widgets.indices.filter { sizeGroup(for: widgets[$0]) == group }
                guard indices.count >= 2 else { continue }
                let target = targetGroupSize(indices.map { widgets[$0].sizeDp })
                for idx in indices where widgets[idx].sizeDp != target {
                    widgets[idx].sizeDp = target
                    changed += 1
                }
            }
        }

        if changed > 0, canvasSize.width > 0, canvasSize.height > 0 {
            var items = makeItems(from: widgets, canvasSize: canvasSize, globalScale: Double(globalScale))
            clampToSafeBounds(&items, canvasSize: canvasSize)
            resolveOverlaps(&items, canvasSize: canvasSize)
            _ = applyPositions(items, to: &widgets, canvasSize: canvasSize)
        }
        return changed
    }
}

private struct KeymapPropertyCardBodyHeightKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = max(value, nextValue())
    }
}

private struct KeymapEditorTopBarHeightKey: PreferenceKey {
    static let defaultValue: CGFloat = 44
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = max(value, nextValue())
    }
}

private enum FloatingKeymapJSONMode: String, Identifiable {
    case importJSON, exportJSON
    var id: String { rawValue }
}

/// 全屏所见即所得悬浮按键编辑器：直接叠加在实时视频画布之上。
/// 拖拽修改归一化坐标、中线 ±1.5% 吸附参考线、属性卡按选中键位置智能避让。
@MainActor struct FloatingKeymapEditorOverlay: View {
    @ObservedObject var store: FloatingKeymapStoreModel
    @ObservedObject var session: RemoteSessionModel
    let platform: String
    let onClose: () -> Void

    @State private var widgets: [FloatingKeymapWidget] = []
    @State private var profileId = ""
    @State private var profileName = ""
    @State private var selectedId: String?
    @State private var guideX = false
    @State private var guideY = false
    @State private var topBarHeight: CGFloat = 44
    @State private var propertyCardContentHeight: CGFloat = 0
    @State private var jsonMode: FloatingKeymapJSONMode?
    @State private var jsonDraft = ""
    @State private var renameDraft = ""
    @State private var showRenameAlert = false
    @State private var newProfileName = ""
    @State private var showNewProfileAlert = false
    @State private var dragOrigins: [String: CGPoint] = [:]
    @State private var frozenFitScale: CGFloat?
    @State private var loaded = false
    @State private var isDirty = false
    @State private var lastRemoteRevision: UInt64 = 0
    @State private var undoStack: [[FloatingKeymapWidget]] = []
    @State private var canvasSize: CGSize = .zero

    private static let uploadByteLimit = 56000
    private static let guideTolerance = 0.015
    private static let maxUndoSnapshots = 10

    private func editorTopPadding(proxySafeTop: CGFloat) -> CGFloat {
        guard UIDevice.current.userInterfaceIdiom == .pad else { return 8 }
        let windowSafeTop = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .first { $0.activationState == .foregroundActive }?
            .windows.first(where: \.isKeyWindow)?.safeAreaInsets.top ?? proxySafeTop
        let effectiveSafeTop = max(proxySafeTop, windowSafeTop)
        return effectiveSafeTop < 28 ? max(8, 30 - effectiveSafeTop) : 8
    }

    var body: some View {
        ZStack(alignment: .topLeading) {
            // 画布独立忽略软键盘安全区，确保弹键盘时悬浮键与底层视频 1:1 锁定不坍缩跳移。
            GeometryReader { canvasProxy in
                canvas(size: canvasProxy.size)
            }
            .ignoresSafeArea(.keyboard)

            // 顶栏与属性卡保留键盘安全区避让。
            GeometryReader { proxy in
                let size = proxy.size
                let topPad = editorTopPadding(proxySafeTop: proxy.safeAreaInsets.top)
                ZStack(alignment: .topLeading) {
                    topBar
                        .padding(.horizontal, 8)
                        .padding(.top, topPad)
                        .background {
                            GeometryReader { barProxy in
                                Color.clear.preference(
                                    key: KeymapEditorTopBarHeightKey.self,
                                    value: barProxy.frame(in: .named("keymapEditorRoot")).maxY)
                            }
                        }
                    if let widget = selectedWidget {
                        let cardMaxHeight = max(64, size.height - topBarHeight - 16)
                        VStack(spacing: 0) {
                            if widget.normY > 0.62 {
                                propertyCard(for: widget, maxHeight: cardMaxHeight)
                                    .padding(.top, topBarHeight + 8)
                                Spacer(minLength: 0)
                            } else {
                                Spacer(minLength: 0)
                                propertyCard(for: widget, maxHeight: cardMaxHeight)
                                    .padding(.bottom, 10)
                            }
                        }
                        .frame(maxWidth: 460)
                        .padding(.horizontal, 10)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                    }
                }
                .frame(width: size.width, height: size.height)
                .onPreferenceChange(KeymapEditorTopBarHeightKey.self) { topBarHeight = $0 }
            }
        }
        .coordinateSpace(name: "keymapEditorRoot")
        .environment(\.layoutDirection, .leftToRight)
        .overlay(alignment: .bottom) {
            if let message = session.floatingToastMessage {
                HudCapsule(text: message)
                    .padding(.horizontal, 16)
                    .padding(.bottom, 14)
                    .allowsHitTesting(false)
                    .transition(.opacity)
            }
        }
        .onAppear {
            if !loaded {
                loadProfile()
                loaded = true
            }
        }
        .onDisappear {
            if isDirty { commitWorking() }
        }
        .onValueChange(of: store.remoteRevision) { revision in
            guard revision != lastRemoteRevision, dragOrigins.isEmpty else { return }
            loadProfile()
        }
        .onValueChange(of: store.state) { state in
            guard dragOrigins.isEmpty else { return }
            // 本地存在未提交改动时，禁止因其他状态变更静默覆盖；仅切换方案或远端拉取时重载。
            if state.activeProfileId != profileId {
                loadProfile()
            } else if !isDirty,
                      let current = state.profiles.first(where: { $0.id == profileId }),
                      current.name != profileName || current.widgets != widgets {
                loadProfile()
            }
        }
        .alert(NSLocalizedString("重命名方案", comment: ""), isPresented: $showRenameAlert) {
            TextField(NSLocalizedString("方案名称", comment: ""), text: $renameDraft)
            Button(NSLocalizedString("确定", comment: "")) { applyRename() }
            Button(NSLocalizedString("取消", comment: ""), role: .cancel) {}
        }
        .alert(NSLocalizedString("新建方案", comment: ""), isPresented: $showNewProfileAlert) {
            TextField(NSLocalizedString("方案名称", comment: ""), text: $newProfileName)
            Button(NSLocalizedString("创建", comment: "")) { createProfile() }
            Button(NSLocalizedString("取消", comment: ""), role: .cancel) {}
        }
        .sheet(item: $jsonMode) { mode in jsonSheet(mode) }
    }

    // MARK: - 画布

    private func canvas(size: CGSize) -> some View {
        let liveFitScale = FloatingKeymapLayoutMetrics.fitScale(
            widgets: widgets, in: size, globalScale: store.state.globalScale)
        // 拖拽过程中冻结起始 fitScale，松手后再重算，避免缩放阶跃引起拖拽抽搐。
        let fitScale = dragOrigins.isEmpty ? liveFitScale : (frozenFitScale ?? liveFitScale)
        return ZStack(alignment: .topLeading) {
            Color.black.opacity(0.18)
                .contentShape(Rectangle())
                .onTapGesture { selectedId = nil }
            if guideX {
                Rectangle()
                    .fill(FloatingGlass.accent.opacity(0.8))
                    .frame(width: 1, height: size.height)
                    .position(x: size.width / 2, y: size.height / 2)
                    .allowsHitTesting(false)
            }
            if guideY {
                Rectangle()
                    .fill(FloatingGlass.accent.opacity(0.8))
                    .frame(width: size.width, height: 1)
                    .position(x: size.width / 2, y: size.height / 2)
                    .allowsHitTesting(false)
            }
            ForEach(widgets) { widget in
                widgetNode(widget, in: size, fitScale: fitScale)
            }
        }
        .frame(width: size.width, height: size.height)
        .onAppear { canvasSize = size }
        .onValueChange(of: size) { canvasSize = $0 }
    }

    private func widgetNode(_ w: FloatingKeymapWidget, in size: CGSize, fitScale: CGFloat) -> some View {
        let sz = FloatingKeymapLayoutMetrics.size(for: w, scale: fitScale, height: size.height)
        let margin: CGFloat = 6
        let cx = CGFloat(w.normX) * size.width
        let cy = CGFloat(w.normY) * size.height
        let x = min(max(cx - sz.width / 2, margin), max(margin, size.width - sz.width - margin))
        let y = min(max(cy - sz.height / 2, margin), max(margin, size.height - sz.height - margin))
        let isSelected = selectedId == w.id
        let labelFont = max(9, min(13, floor(sz.width * 0.28)))
        let radius = min(sz.width, sz.height) / 2
        let alpha = min(max(w.opacity, 0.20), 1.0)
        return ZStack {
            if w.widgetType == .SCROLL_WHEEL {
                Image(systemName: "arrow.up.and.down")
                    .font(.system(size: max(10, min(16, sz.width * 0.34)), weight: .semibold))
                    .foregroundStyle(.white.opacity(0.92))
            } else {
                Text(w.displayLabel(platform: platform))
                    .font(.system(size: labelFont, weight: .semibold))
                    .foregroundStyle(.white)
                    .lineLimit(2)
                    .minimumScaleFactor(0.58)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 3)
            }
        }
        .frame(width: sz.width, height: sz.height)
        .background(
            RoundedRectangle(cornerRadius: radius, style: .continuous)
                .fill(isSelected
                      ? Color(red: 0x18 / 255, green: 0x28 / 255, blue: 0x42 / 255).opacity(0.96)
                      : Color(red: 0x14 / 255, green: 0x14 / 255, blue: 0x1A / 255).opacity(alpha))
        )
        .overlay(
            RoundedRectangle(cornerRadius: radius, style: .continuous)
                .strokeBorder(isSelected ? FloatingGlass.accent : Color.white.opacity(0.18),
                              lineWidth: isSelected ? 2 : 0.9)
        )
        .shadow(color: .black.opacity(0.28), radius: 6, y: 2)
        .contentShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
        .position(x: x + sz.width / 2, y: y + sz.height / 2)
        .gesture(
            DragGesture(minimumDistance: 0, coordinateSpace: .named("keymapEditorRoot"))
                .onChanged { value in
                    if dragOrigins[w.id] == nil {
                        if frozenFitScale == nil { frozenFitScale = fitScale }
                        // 记录钳制后的真实视觉中心比例，消除贴边拖拽跳移与死区。
                        let visualCenterX = (x + sz.width / 2) / max(size.width, 1)
                        let visualCenterY = (y + sz.height / 2) / max(size.height, 1)
                        dragOrigins[w.id] = CGPoint(x: visualCenterX, y: visualCenterY)
                        selectedId = w.id
                    }
                    guard let origin = dragOrigins[w.id] else { return }
                    let rawX = (origin.x * size.width + value.translation.width) / max(size.width, 1)
                    let rawY = (origin.y * size.height + value.translation.height) / max(size.height, 1)
                    var nx = min(max(Double(rawX), 0.04), 0.96)
                    var ny = min(max(Double(rawY), 0.06), 0.94)
                    let snapX = abs(nx - 0.5) < Self.guideTolerance
                    let snapY = abs(ny - 0.5) < Self.guideTolerance
                    guideX = snapX
                    guideY = snapY
                    if snapX { nx = 0.5 }
                    if snapY { ny = 0.5 }
                    mutateWidget(w.id) { next in
                        next.normX = nx
                        next.normY = ny
                    }
                }
                .onEnded { _ in
                    dragOrigins[w.id] = nil
                    if dragOrigins.isEmpty { frozenFitScale = nil }
                    guideX = false
                    guideY = false
                }
        )
        .accessibilityLabel(w.displayLabel(platform: platform))
    }

    // MARK: - 顶部工具栏

    private var topBar: some View {
        HStack(spacing: 6) {
            profileMenu
            addWidgetMenu
            organizeMenu
            Spacer(minLength: 4)
            Button(action: finishEditing) {
                Text(NSLocalizedString("完成", comment: ""))
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 14)
                    .frame(height: 34)
                    .background(FloatingGlass.accent, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            }
            .buttonStyle(.plain)
            .fixedSize(horizontal: true, vertical: false)
            .accessibilityLabel(NSLocalizedString("完成编辑", comment: ""))
        }
        .padding(.horizontal, 6)
        .frame(height: 44)
        .background(FloatingGlass.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .strokeBorder(FloatingGlass.hairline, lineWidth: 1)
        }
        .shadow(color: .black.opacity(0.35), radius: 12, y: 5)
    }

    private var profileMenu: some View {
        Menu {
            Section(NSLocalizedString("方案", comment: "")) {
                ForEach(store.state.profiles) { p in
                    Button {
                        switchProfile(p.id)
                    } label: {
                        if p.id == profileId {
                            Label(p.name, systemImage: "checkmark")
                        } else {
                            Text(p.name)
                        }
                    }
                }
            }
            Divider()
            Button {
                renameDraft = profileName
                showRenameAlert = true
            } label: {
                Label(NSLocalizedString("重命名方案", comment: ""), systemImage: "pencil")
            }
            Button {
                newProfileName = ""
                showNewProfileAlert = true
            } label: {
                Label(NSLocalizedString("新建方案", comment: ""), systemImage: "plus.square")
            }
            Button {
                duplicateProfile()
            } label: {
                Label(NSLocalizedString("复制方案", comment: ""), systemImage: "doc.on.doc")
            }
            Button(role: .destructive) {
                deleteProfile()
            } label: {
                Label(NSLocalizedString("删除方案", comment: ""), systemImage: "trash")
            }
            Divider()
            Button {
                uploadToHost()
            } label: {
                Label(NSLocalizedString("上传到电脑", comment: ""), systemImage: "arrow.up.circle")
            }
            .disabled(session.keymapSyncInFlight || !session.isConnected || session.viewOnly)
            Button {
                fetchFromHost()
            } label: {
                Label(NSLocalizedString("从电脑拉取", comment: ""), systemImage: "arrow.down.circle")
            }
            .disabled(session.keymapSyncInFlight || !session.isConnected)
            Divider()
            Button {
                jsonDraft = exportWorkingJSON()
                jsonMode = .exportJSON
            } label: {
                Label(NSLocalizedString("导出 JSON", comment: ""), systemImage: "doc.text")
            }
            Button {
                jsonDraft = ""
                jsonMode = .importJSON
            } label: {
                Label(NSLocalizedString("导入 JSON", comment: ""), systemImage: "square.and.arrow.down")
            }
        } label: {
            HStack(spacing: 4) {
                Text(profileName.isEmpty ? NSLocalizedString("方案", comment: "") : profileName)
                    .font(.system(size: 13, weight: .semibold))
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .frame(maxWidth: 104)
                Image(systemName: "chevron.down")
                    .font(.system(size: 10, weight: .semibold))
            }
            .foregroundStyle(FloatingGlass.textPrimary)
            .padding(.horizontal, 10)
            .frame(height: 34)
            .background(FloatingGlass.controlFill, in: Capsule())
            .overlay(Capsule().strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.8))
        }
        .buttonStyle(.plain)
        .layoutPriority(-1)
        .accessibilityLabel(NSLocalizedString("按键方案", comment: ""))
    }

    private var addWidgetMenu: some View {
        Menu {
            ForEach(FloatingWidgetType.allCases, id: \.self) { type in
                Button(type.defaultTitle) { addWidget(type) }
            }
        } label: {
            HStack(spacing: 4) {
                Image(systemName: "plus")
                    .font(.system(size: 11, weight: .bold))
                Text(NSLocalizedString("添加按键", comment: ""))
                    .font(.system(size: 13, weight: .semibold))
                    .lineLimit(1)
            }
            .foregroundStyle(FloatingGlass.textPrimary)
            .padding(.horizontal, 10)
            .frame(height: 34)
            .background(FloatingGlass.controlFill, in: Capsule())
            .overlay(Capsule().strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.8))
        }
        .disabled(widgets.count >= 48)
        .buttonStyle(.plain)
        .fixedSize(horizontal: true, vertical: false)
        .accessibilityLabel(NSLocalizedString("添加按键", comment: ""))
    }

    private var organizeMenu: some View {
        Menu {
            Button {
                runAutoAlign()
            } label: {
                Label(NSLocalizedString("自动对齐", comment: ""), systemImage: "align.horizontal.center")
            }
            .disabled(widgets.count < 2)
            Button {
                runUnifySizes()
            } label: {
                Label(NSLocalizedString("统一按钮大小", comment: ""), systemImage: "square.resize")
            }
            .disabled(widgets.count < 2)
            Divider()
            Button {
                undoOrganize()
            } label: {
                Label(NSLocalizedString("撤销上次整理", comment: ""), systemImage: "arrow.uturn.backward")
            }
            .disabled(undoStack.isEmpty)
        } label: {
            HStack(spacing: 4) {
                Image(systemName: "square.grid.2x2")
                    .font(.system(size: 11, weight: .semibold))
                Text(NSLocalizedString("整理", comment: ""))
                    .font(.system(size: 13, weight: .semibold))
                    .lineLimit(1)
            }
            .foregroundStyle(FloatingGlass.textPrimary)
            .padding(.horizontal, 10)
            .frame(height: 34)
            .background(FloatingGlass.controlFill, in: Capsule())
            .overlay(Capsule().strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.8))
        }
        .buttonStyle(.plain)
        .fixedSize(horizontal: true, vertical: false)
        .accessibilityLabel(NSLocalizedString("整理按键布局", comment: ""))
    }

    // MARK: - 属性卡

    private var selectedWidget: FloatingKeymapWidget? {
        guard let selectedId else { return nil }
        return widgets.first { $0.id == selectedId }
    }

    private func propertyCard(for w: FloatingKeymapWidget, maxHeight: CGFloat) -> some View {
        // 单一 ScrollView + 实测内容高度：避免 ViewThatFits 在弹软键盘时销毁重建 TextField 导致失焦，
        // 同时保持内容未超限时紧凑贴合不留多余黑底（100% 兼容 iOS 16.0）。
        ScrollView(.vertical, showsIndicators: true) {
            propertyCardBody(for: w)
                .background {
                    GeometryReader { bodyProxy in
                        Color.clear.preference(
                            key: KeymapPropertyCardBodyHeightKey.self,
                            value: bodyProxy.size.height)
                    }
                }
        }
        .frame(maxHeight: propertyCardContentHeight > 0 ? min(propertyCardContentHeight, maxHeight) : maxHeight)
        .onPreferenceChange(KeymapPropertyCardBodyHeightKey.self) { height in
            if height > 0, abs(height - propertyCardContentHeight) > 0.5 {
                propertyCardContentHeight = height
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .background {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(FloatingGlass.surface)
                .shadow(color: .black.opacity(0.35), radius: 14, y: 6)
        }
        .overlay {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(FloatingGlass.hairline, lineWidth: 1)
        }
    }

    private func propertyCardBody(for w: FloatingKeymapWidget) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 6) {
                Text(w.displayLabel(platform: platform))
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(FloatingGlass.textPrimary)
                    .lineLimit(1)
                Spacer(minLength: 4)
                Button(role: .destructive) {
                    deleteWidget(w.id)
                } label: {
                    Text(NSLocalizedString("删除", comment: ""))
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(FloatingGlass.error)
                        .padding(.horizontal, 10)
                        .frame(height: 32)
                        .background(FloatingGlass.destructiveSoft, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                        .overlay {
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .strokeBorder(FloatingGlass.error.opacity(0.45), lineWidth: 0.8)
                        }
                }
                .buttonStyle(.plain)
            }
            TextField(NSLocalizedString("显示文字（留空自动命名）", comment: ""), text: labelBinding(w.id))
                .textFieldStyle(.plain)
                .submitLabel(.done)
                .font(.system(size: 13))
                .foregroundStyle(FloatingGlass.textPrimary)
                .padding(.horizontal, 9)
                .padding(.vertical, 7)
                .background(FloatingGlass.inputFill, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.8)
                }
            HStack(spacing: 6) {
                Text(NSLocalizedString("动作", comment: ""))
                    .font(.system(size: 11))
                    .foregroundStyle(FloatingGlass.textSecondary)
                Menu {
                    ForEach(FloatingWidgetType.allCases, id: \.self) { type in
                        Button(type.defaultTitle) { setType(w.id, type) }
                    }
                } label: {
                    chip(w.widgetType.defaultTitle)
                }
                .buttonStyle(.plain)
                if w.widgetType == .SINGLE_KEY || w.widgetType == .COMBO_KEY {
                    Menu {
                        ForEach(FloatingKeymapCatalog.catalogEntries) { entry in
                            Button(entry.label) { setKey(w.id, entry.id) }
                        }
                    } label: {
                        bindingChip(for: w)
                    }
                    .buttonStyle(.plain)
                }
                Spacer(minLength: 0)
            }
            if w.widgetType == .COMBO_KEY {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 5) {
                        ForEach(FloatingKeymapCatalog.modifierOptions) { item in
                            let on = w.modifiers.contains(item.id)
                            Button(item.label) { toggleModifier(w.id, item.id) }
                                .buttonStyle(.plain)
                                .font(.system(size: 11, weight: on ? .semibold : .regular))
                                .foregroundStyle(on ? Color.white : FloatingGlass.textPrimary)
                                .padding(.horizontal, 8)
                                .frame(height: 30)
                                .background(on ? FloatingGlass.accent : FloatingGlass.controlFill,
                                            in: RoundedRectangle(cornerRadius: 7, style: .continuous))
                        }
                    }
                }
            }
            sliderRow(title: NSLocalizedString("大小", comment: ""),
                      valueText: "\(w.sizeDp) dp",
                      binding: sizeBinding(w.id), range: 36...88, step: 2)
            sliderRow(title: NSLocalizedString("透明", comment: ""),
                      valueText: "\(Int((w.opacity * 100).rounded()))%",
                      binding: opacityBinding(w.id), range: 0.20...1.0, step: 0.02)
        }
        .padding(12)
    }

    private func sliderRow(title: String, valueText: String,
                           binding: Binding<Double>, range: ClosedRange<Double>, step: Double) -> some View {
        HStack(spacing: 8) {
            Text(title)
                .font(.system(size: 11))
                .foregroundStyle(FloatingGlass.textSecondary)
                .frame(width: 32, alignment: .leading)
            Slider(value: binding, in: range, step: step)
                .tint(FloatingGlass.accent)
            Text(valueText)
                .font(.system(size: 11, weight: .medium).monospacedDigit())
                .foregroundStyle(FloatingGlass.textPrimary)
                .frame(width: 48, alignment: .trailing)
        }
    }

    private func bindingChip(for w: FloatingKeymapWidget) -> some View {
        let keyLabel = FloatingKeymapCatalog.keyLabel(w.key, platform: platform)
        return chip(keyLabel.isEmpty ? NSLocalizedString("按键", comment: "") : keyLabel)
    }

    private func chip(_ title: String) -> some View {
        HStack(spacing: 3) {
            Text(title)
                .font(.system(size: 11, weight: .medium))
                .lineLimit(1)
            Image(systemName: "chevron.down")
                .font(.system(size: 8, weight: .semibold))
        }
        .foregroundStyle(FloatingGlass.textPrimary)
        .padding(.horizontal, 8)
        .frame(height: 30)
        .background(FloatingGlass.controlFill, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 7, style: .continuous)
                .strokeBorder(FloatingGlass.controlBorder, lineWidth: 0.8)
        }
    }

    // MARK: - 绑定与编辑

    private func labelBinding(_ id: String) -> Binding<String> {
        Binding(get: { widgets.first(where: { $0.id == id })?.label ?? "" },
                set: { value in mutateWidget(id) { $0.label = value } })
    }

    private func sizeBinding(_ id: String) -> Binding<Double> {
        Binding(get: { Double(widgets.first(where: { $0.id == id })?.sizeDp ?? 48) },
                set: { value in mutateWidget(id) { $0.sizeDp = min(max(Int(value.rounded()), 36), 88) } })
    }

    private func opacityBinding(_ id: String) -> Binding<Double> {
        Binding(get: { widgets.first(where: { $0.id == id })?.opacity ?? 0.78 },
                set: { value in mutateWidget(id) { $0.opacity = min(max(value, 0.20), 1.0) } })
    }

    private func mutateWidget(_ id: String, _ transform: (inout FloatingKeymapWidget) -> Void) {
        guard let idx = widgets.firstIndex(where: { $0.id == id }) else { return }
        let old = widgets[idx]
        var next = old
        transform(&next)
        if old.type != next.type || old.key != next.key || old.modifiers != next.modifiers {
            if next.label == old.automaticLabel(platform: platform) { next.label = "" }
        }
        next.modifiers = FloatingKeymapCatalog.normalizeModifiers(next.modifiers)
        next.normX = min(max(next.normX, 0.04), 0.96)
        next.normY = min(max(next.normY, 0.06), 0.94)
        next.sizeDp = min(max(next.sizeDp, 36), 88)
        next.opacity = min(max(next.opacity, 0.20), 1.0)
        widgets[idx] = next
        isDirty = true
    }

    private func setType(_ id: String, _ type: FloatingWidgetType) {
        mutateWidget(id) { next in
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
        }
    }

    private func setKey(_ id: String, _ key: Int) {
        mutateWidget(id) { $0.key = key }
    }

    private func toggleModifier(_ id: String, _ code: Int) {
        mutateWidget(id) { next in
            if let idx = next.modifiers.firstIndex(of: code) {
                next.modifiers.remove(at: idx)
            } else {
                next.modifiers.append(code)
            }
        }
    }

    private func deleteWidget(_ id: String) {
        widgets.removeAll { $0.id == id }
        if selectedId == id { selectedId = nil }
        dragOrigins[id] = nil
        if dragOrigins.isEmpty { frozenFitScale = nil }
        isDirty = true
    }

    private func addWidget(_ type: FloatingWidgetType) {
        guard widgets.count < 48 else { return }
        let slot = freeSlot(in: widgets)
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
        widgets.append(w)
        selectedId = w.id
        isDirty = true
    }

    private func freeSlot(in widgets: [FloatingKeymapWidget]) -> (x: Double, y: Double) {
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

    // MARK: - 自动整理与撤销

    private func pushUndoSnapshot(_ snapshot: [FloatingKeymapWidget]) {
        if undoStack.last == snapshot { return }
        undoStack.append(snapshot)
        if undoStack.count > Self.maxUndoSnapshots {
            undoStack.removeFirst(undoStack.count - Self.maxUndoSnapshots)
        }
    }

    private func runAutoAlign() {
        guard canvasSize.width > 0, canvasSize.height > 0 else {
            session.showFloatingToast(NSLocalizedString("画布未就绪，请稍后重试", comment: ""))
            return
        }
        var next = widgets
        let changed = FloatingKeymapLayoutOrganizer.autoAlign(
            &next, canvasSize: canvasSize, globalScale: CGFloat(store.state.globalScale))
        guard changed > 0 else {
            session.showFloatingToast(NSLocalizedString("当前布局已整齐，无需调整", comment: ""))
            return
        }
        pushUndoSnapshot(widgets)
        widgets = next
        isDirty = true
        session.showFloatingToast(String(
            format: NSLocalizedString("已对齐 %1$@ 个按键", comment: ""), String(changed)))
    }

    private func runUnifySizes() {
        guard canvasSize.width > 0, canvasSize.height > 0 else {
            session.showFloatingToast(NSLocalizedString("画布未就绪，请稍后重试", comment: ""))
            return
        }
        var next = widgets
        let changed = FloatingKeymapLayoutOrganizer.unifySizes(
            &next, selectedId: selectedId, canvasSize: canvasSize, globalScale: CGFloat(store.state.globalScale))
        guard changed > 0 else {
            session.showFloatingToast(NSLocalizedString("按键大小已一致，无需调整", comment: ""))
            return
        }
        pushUndoSnapshot(widgets)
        widgets = next
        isDirty = true
        session.showFloatingToast(String(
            format: NSLocalizedString("已统一 %1$@ 个按键大小", comment: ""), String(changed)))
    }

    private func undoOrganize() {
        guard let previous = undoStack.popLast() else { return }
        widgets = previous
        if let selectedId, !widgets.contains(where: { $0.id == selectedId }) {
            self.selectedId = nil
        }
        isDirty = true
        session.showFloatingToast(NSLocalizedString("已撤销上次整理", comment: ""))
    }

    // MARK: - 方案与同步

    private func loadProfile() {
        let profile = store.activeProfile
        profileId = profile.id
        profileName = profile.name
        widgets = profile.widgets
        selectedId = nil
        dragOrigins = [:]
        frozenFitScale = nil
        guideX = false
        guideY = false
        isDirty = false
        undoStack.removeAll()
        lastRemoteRevision = store.remoteRevision
    }

    private func commitWorking() {
        guard !profileId.isEmpty else { return }
        if store.activeProfile.id != profileId {
            store.selectProfile(profileId)
        }
        store.updateProfile(name: profileName, widgets: widgets)
        isDirty = false
    }

    private func switchProfile(_ id: String) {
        guard id != profileId else { return }
        commitWorking()
        store.selectProfile(id)
        loadProfile()
    }

    private func applyRename() {
        let clean = renameDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        profileName = String(clean.prefix(32))
        isDirty = true
    }

    private func createProfile() {
        commitWorking()
        let name = newProfileName.trimmingCharacters(in: .whitespacesAndNewlines)
        store.createProfile(name: name)
        loadProfile()
    }

    private func duplicateProfile() {
        commitWorking()
        store.duplicateActiveProfile()
        loadProfile()
    }

    private func deleteProfile() {
        store.deleteActiveProfile()
        loadProfile()
    }

    private func finishEditing() {
        commitWorking()
        onClose()
    }

    private func uploadToHost() {
        commitWorking()
        let byteCount = CrossDeskKeymapVault.localFloatingKeymapJSON().utf8.count
        guard byteCount <= Self.uploadByteLimit else {
            session.showFloatingToast(String(
                format: NSLocalizedString("按键方案 %1$ld 字节，超过上限 %2$ld 字节，请精简后重试", comment: ""),
                byteCount, Self.uploadByteLimit))
            return
        }
        session.uploadKeymapToRemoteHost()
    }

    private func fetchFromHost() {
        commitWorking()
        session.fetchKeymapFromRemoteHost()
    }

    private func workingState() -> FloatingKeymapState {
        var state = store.state
        if let idx = state.profiles.firstIndex(where: { $0.id == profileId }) {
            state.profiles[idx].name = profileName
            state.profiles[idx].widgets = widgets
        }
        return state
    }

    private func exportWorkingJSON() -> String {
        guard let data = try? JSONEncoder().encode(workingState()) else { return "" }
        return String(decoding: data, as: UTF8.self)
    }

    private func applyImportedJSON() {
        let data = Data(jsonDraft.utf8)
        guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              root["data"] == nil,
              let profiles = root["profiles"] as? [[String: Any]], !profiles.isEmpty else {
            session.showFloatingToast(NSLocalizedString("请粘贴悬浮按键布局 JSON（含 profiles 字段），而不是中转存档报文", comment: ""))
            return
        }
        guard let parsed = try? JSONDecoder().decode(FloatingKeymapState.self, from: data),
              store.replaceState(parsed) else {
            session.showFloatingToast(NSLocalizedString("按键 JSON 格式无效或过大", comment: ""))
            return
        }
        loadProfile()
        jsonMode = nil
        session.showFloatingToast(NSLocalizedString("已应用悬浮按键方案", comment: ""))
    }

    private func jsonSheet(_ mode: FloatingKeymapJSONMode) -> some View {
        NavigationStack {
            VStack(spacing: 12) {
                Text(mode == .importJSON
                     ? NSLocalizedString("可直接粘贴安卓端导出的 FloatingKeymap JSON，或与电脑互导：", comment: "")
                     : NSLocalizedString("复制以下 JSON 到安卓端或电脑端导入：", comment: ""))
                    .font(.caption)
                    .foregroundStyle(FloatingGlass.textSecondary)
                    .padding(.horizontal)
                TextEditor(text: $jsonDraft)
                    .font(.system(size: 12, design: .monospaced))
                    .frame(minHeight: 220)
                    .overlay(RoundedRectangle(cornerRadius: 8).stroke(FloatingGlass.controlBorder))
                    .padding(.horizontal)
                if mode == .importJSON {
                    Button(NSLocalizedString("校验并应用此 JSON", comment: "")) { applyImportedJSON() }
                        .buttonStyle(FloatingGlassButtonStyle(prominent: true))
                        .padding(.horizontal)
                } else {
                    Button(NSLocalizedString("复制到剪贴板", comment: "")) {
                        UIPasteboard.general.string = jsonDraft
                        session.showFloatingToast(NSLocalizedString("已复制按键 JSON", comment: ""))
                    }
                    .buttonStyle(FloatingGlassButtonStyle(prominent: true))
                    .padding(.horizontal)
                }
                Spacer()
            }
            .padding(.top, 12)
            .background(FloatingGlass.surface.ignoresSafeArea())
            .environment(\.colorScheme, .dark)
            .navigationTitle(mode == .importJSON
                             ? NSLocalizedString("导入按键 JSON", comment: "")
                             : NSLocalizedString("导出按键 JSON", comment: ""))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(NSLocalizedString("关闭", comment: "")) { jsonMode = nil }
                }
            }
        }
        .safeAreaInset(edge: .bottom) { KeymapNotice(message: session.floatingToastMessage) }
        .presentationDetents([.large])
        .preferredColorScheme(.dark)
    }
}
