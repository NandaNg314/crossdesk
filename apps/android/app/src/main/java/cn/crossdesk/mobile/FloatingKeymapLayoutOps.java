package cn.crossdesk.mobile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 自定义悬浮按键布局整理的纯静态算法（无 UI 依赖，便于单测）。
 * 提供「自动对齐」（Y 行 / X 列聚类、中心吸附、子组等间距与防重叠）与「统一按钮大小」。
 */
final class FloatingKeymapLayoutOps {
    private static final float CHANGE_EPSILON = 0.0002f;
    private static final float NORM_MIN_X = 0.04f;
    private static final float NORM_MAX_X = 0.96f;
    private static final float NORM_MIN_Y = 0.06f;
    private static final float NORM_MAX_Y = 0.94f;
    private static final int MAX_COLLISION_ROUNDS = 12;

    /** 按外形比例划分的尺寸统一族。 */
    enum SizeGroup {
        STANDARD_BUTTON,
        SCROLL_WHEEL;

        static SizeGroup of(FloatingKeymapStore.Widget widget) {
            return widget != null && widget.type == FloatingKeymapStore.WidgetType.SCROLL_WHEEL
                    ? SCROLL_WHEEL : STANDARD_BUTTON;
        }
    }

    private FloatingKeymapLayoutOps() {}

    /** 按画布逻辑像素坐标执行自动对齐（density = 1f），返回发生变化的控件数。 */
    static int autoAlign(List<FloatingKeymapStore.Widget> widgets, int canvasW, int canvasH, float globalScale) {
        return autoAlign(widgets, canvasW, canvasH, globalScale, 1f);
    }

    /** 按实际渲染尺寸执行自动对齐（与 FloatingKeymapOverlay 宽高公式一致），返回发生变化的控件数。 */
    static int autoAlign(List<FloatingKeymapStore.Widget> widgets, int canvasW, int canvasH,
                         float globalScale, float density) {
        if (widgets == null || widgets.isEmpty() || canvasW <= 0 || canvasH <= 0) return 0;
        float d = sanitizeDensity(density);
        int n = widgets.size();
        float[] origX = new float[n];
        float[] origY = new float[n];
        float[] cx = new float[n];
        float[] cy = new float[n];
        float[] w = new float[n];
        float[] h = new float[n];
        boolean[] isWheel = new boolean[n];

        boolean[] wasNonFinite = new boolean[n];

        for (int i = 0; i < n; i++) {
            FloatingKeymapStore.Widget widget = widgets.get(i);
            origX[i] = widget.normX;
            origY[i] = widget.normY;
            boolean badX = !Float.isFinite(widget.normX);
            boolean badY = !Float.isFinite(widget.normY);
            wasNonFinite[i] = badX || badY;
            float safeX = badX ? 0.5f : widget.normX;
            float safeY = badY ? 0.5f : widget.normY;
            isWheel[i] = widget.type == FloatingKeymapStore.WidgetType.SCROLL_WHEEL;
            int baseDp = effectiveBaseDp(widget.sizeDp, globalScale);
            w[i] = widgetWidthPx(isWheel[i], baseDp, d);
            h[i] = widgetHeightPx(isWheel[i], baseDp, d, canvasH);
            cx[i] = safeX * canvasW;
            cy[i] = safeY * canvasH;
        }

        // 1. Y 行聚类 + 行内 X 邻近子组等间距微调
        List<List<Integer>> rows = clusterAxis(cy, h, isWheel, d, n);
        for (List<Integer> row : rows) {
            if (row.size() >= 2) {
                float targetY = medianOfIndices(cy, row);
                if (Math.abs(targetY - canvasH / 2f) <= 8f * d) targetY = canvasH / 2f;
                for (int idx : row) cy[idx] = targetY;
            }
            if (row.size() >= 3) {
                distributeSubGroups(row, cx, w, d);
            }
        }

        // 2. X 列聚类 + 列内 Y 邻近子组等间距微调
        List<List<Integer>> cols = clusterAxis(cx, w, isWheel, d, n);
        for (List<Integer> col : cols) {
            if (col.size() >= 2) {
                float targetX = medianOfIndices(cx, col);
                if (Math.abs(targetX - canvasW / 2f) <= 8f * d) targetX = canvasW / 2f;
                for (int idx : col) cx[idx] = targetX;
            }
            if (col.size() >= 3) {
                distributeSubGroups(col, cy, h, d);
            }
        }

        // 3. 安全边界钳制 + 最多 12 轮防重叠推开（minGap = 4dp，严格大于 fitScale 的 2dp 门槛）
        clampAll(cx, cy, w, h, canvasW, canvasH, d);
        resolveCollisions(cx, cy, w, h, canvasW, canvasH, d);

        int changed = 0;
        for (int i = 0; i < n; i++) {
            float nx = clamp(round4(cx[i] / canvasW), NORM_MIN_X, NORM_MAX_X);
            float ny = clamp(round4(cy[i] / canvasH), NORM_MIN_Y, NORM_MAX_Y);
            if (wasNonFinite[i] || Math.abs(nx - origX[i]) >= CHANGE_EPSILON || Math.abs(ny - origY[i]) >= CHANGE_EPSILON) {
                FloatingKeymapStore.Widget widget = widgets.get(i);
                widget.normX = nx;
                widget.normY = ny;
                changed++;
            }
        }
        return changed;
    }

    /** 按画布逻辑像素坐标执行统一按钮大小（density = 1f），返回发生变化的控件数。 */
    static int unifySizes(List<FloatingKeymapStore.Widget> widgets, String selectedId,
                          int canvasW, int canvasH, float globalScale) {
        return unifySizes(widgets, selectedId, canvasW, canvasH, globalScale, 1f);
    }

    /**
     * 统一同族控件的 sizeDp，并在放大引发重叠或越界时自动执行边界钳制与最小位移推开。
     * 返回尺寸或位置实际发生变化的控件数。
     */
    static int unifySizes(List<FloatingKeymapStore.Widget> widgets, String selectedId,
                          int canvasW, int canvasH, float globalScale, float density) {
        if (widgets == null || widgets.isEmpty()) return 0;
        float d = sanitizeDensity(density);
        int n = widgets.size();
        int[] origSize = new int[n];
        float[] origX = new float[n];
        float[] origY = new float[n];

        List<FloatingKeymapStore.Widget> stdGroup = new ArrayList<>();
        List<FloatingKeymapStore.Widget> wheelGroup = new ArrayList<>();
        FloatingKeymapStore.Widget selected = null;
        for (int i = 0; i < n; i++) {
            FloatingKeymapStore.Widget widget = widgets.get(i);
            origSize[i] = widget.sizeDp;
            origX[i] = widget.normX;
            origY[i] = widget.normY;
            if (SizeGroup.of(widget) == SizeGroup.SCROLL_WHEEL) wheelGroup.add(widget);
            else stdGroup.add(widget);
            if (selectedId != null && !selectedId.isEmpty() && selectedId.equals(widget.id)) {
                selected = widget;
            }
        }

        boolean sizeGrew = false;
        if (selected != null) {
            SizeGroup targetGroup = SizeGroup.of(selected);
            List<FloatingKeymapStore.Widget> members =
                    targetGroup == SizeGroup.SCROLL_WHEEL ? wheelGroup : stdGroup;
            if (members.size() >= 2) {
                int target = clampSize(selected.sizeDp);
                sizeGrew = applyTargetSize(members, target);
            } else if (stdGroup.size() >= 2) {
                // 选中控件所在族仅 1 个时，回退对标准按钮族执行统计统一
                int target = computeGroupTargetSize(stdGroup);
                sizeGrew = applyTargetSize(stdGroup, target);
            }
        } else {
            if (stdGroup.size() >= 2) {
                sizeGrew |= applyTargetSize(stdGroup, computeGroupTargetSize(stdGroup));
            }
            if (wheelGroup.size() >= 2) {
                sizeGrew |= applyTargetSize(wheelGroup, computeGroupTargetSize(wheelGroup));
            }
        }

        if (canvasW > 0 && canvasH > 0) {
            float[] cx = new float[n];
            float[] cy = new float[n];
            float[] w = new float[n];
            float[] h = new float[n];
            boolean anyNonFinite = false;
            for (int i = 0; i < n; i++) {
                FloatingKeymapStore.Widget widget = widgets.get(i);
                boolean badX = !Float.isFinite(widget.normX);
                boolean badY = !Float.isFinite(widget.normY);
                if (badX || badY) anyNonFinite = true;
                float safeX = badX ? 0.5f : widget.normX;
                float safeY = badY ? 0.5f : widget.normY;
                boolean isWheel = widget.type == FloatingKeymapStore.WidgetType.SCROLL_WHEEL;
                int baseDp = effectiveBaseDp(widget.sizeDp, globalScale);
                w[i] = widgetWidthPx(isWheel, baseDp, d);
                h[i] = widgetHeightPx(isWheel, baseDp, d, canvasH);
                cx[i] = safeX * canvasW;
                cy[i] = safeY * canvasH;
            }
            if (sizeGrew || anyNonFinite || hasOverlapOrOutOfBounds(cx, cy, w, h, canvasW, canvasH, d)) {
                clampAll(cx, cy, w, h, canvasW, canvasH, d);
                resolveCollisions(cx, cy, w, h, canvasW, canvasH, d);
                for (int i = 0; i < n; i++) {
                    float nx = clamp(round4(cx[i] / canvasW), NORM_MIN_X, NORM_MAX_X);
                    float ny = clamp(round4(cy[i] / canvasH), NORM_MIN_Y, NORM_MAX_Y);
                    if (!Float.isFinite(origX[i]) || !Float.isFinite(origY[i])
                            || Math.abs(nx - origX[i]) >= CHANGE_EPSILON || Math.abs(ny - origY[i]) >= CHANGE_EPSILON) {
                        widgets.get(i).normX = nx;
                        widgets.get(i).normY = ny;
                    }
                }
            }
        }

        int changed = 0;
        for (int i = 0; i < n; i++) {
            FloatingKeymapStore.Widget widget = widgets.get(i);
            if (widget.sizeDp != origSize[i]
                    || !Float.isFinite(origX[i]) || !Float.isFinite(origY[i])
                    || Math.abs(widget.normX - origX[i]) >= CHANGE_EPSILON
                    || Math.abs(widget.normY - origY[i]) >= CHANGE_EPSILON) {
                changed++;
            }
        }
        return changed;
    }

    private static boolean applyTargetSize(List<FloatingKeymapStore.Widget> members, int targetSize) {
        boolean grew = false;
        for (FloatingKeymapStore.Widget widget : members) {
            if (targetSize > widget.sizeDp) grew = true;
            widget.sizeDp = targetSize;
        }
        return grew;
    }

    /** 统计众数（平局取最接近中位数者）；若尺寸互不相同取中位数并向偶数圆整。 */
    private static int computeGroupTargetSize(List<FloatingKeymapStore.Widget> members) {
        int m = members.size();
        int[] sorted = new int[m];
        Map<Integer, Integer> freq = new HashMap<>();
        int maxFreq = 0;
        for (int i = 0; i < m; i++) {
            int s = clampSize(members.get(i).sizeDp);
            sorted[i] = s;
            int count = freq.merge(s, 1, Integer::sum);
            if (count > maxFreq) maxFreq = count;
        }
        Arrays.sort(sorted);
        double median = (m % 2 == 1)
                ? sorted[m / 2]
                : (sorted[m / 2 - 1] + sorted[m / 2]) / 2.0;

        if (maxFreq <= 1) {
            return clampSize((int) Math.rint(median));
        }

        int bestSize = sorted[m / 2];
        double bestDist = Double.MAX_VALUE;
        for (Map.Entry<Integer, Integer> entry : freq.entrySet()) {
            if (entry.getValue() != maxFreq) continue;
            int size = entry.getKey();
            double dist = Math.abs(size - median);
            if (dist < bestDist - 1e-6 || (Math.abs(dist - bestDist) <= 1e-6 && size < bestSize)) {
                bestDist = dist;
                bestSize = size;
            }
        }
        return clampSize(bestSize);
    }

    private static List<List<Integer>> clusterAxis(float[] center, float[] size,
                                                   boolean[] isWheel, float d, int n) {
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        Arrays.sort(order, Comparator.comparingDouble(i -> center[i]));

        List<List<Integer>> clusters = new ArrayList<>();
        List<Integer> current = new ArrayList<>();
        current.add(order[0]);
        float sum = center[order[0]];
        float minVal = center[order[0]];
        float maxVal = center[order[0]];

        for (int k = 1; k < n; k++) {
            int idx = order[k];
            float mean = sum / current.size();
            boolean mixedWheel = false;
            float minSize = size[idx];
            for (int member : current) {
                if (isWheel[member] != isWheel[idx]) mixedWheel = true;
                if (size[member] < minSize) minSize = size[member];
            }
            float tol = mixedWheel
                    ? 0.35f * minSize
                    : Math.max(14f * d, 0.55f * minSize);
            float span = Math.max(maxVal, center[idx]) - Math.min(minVal, center[idx]);
            if (Math.abs(center[idx] - mean) <= tol && span <= 1.35f * tol) {
                current.add(idx);
                sum += center[idx];
                minVal = Math.min(minVal, center[idx]);
                maxVal = Math.max(maxVal, center[idx]);
            } else {
                clusters.add(current);
                current = new ArrayList<>();
                current.add(idx);
                sum = center[idx];
                minVal = center[idx];
                maxVal = center[idx];
            }
        }
        clusters.add(current);
        return clusters;
    }

    /** 对同一行/列内相邻净距足够近的连续子组（>=3 个）做首尾锚定等间距分布。 */
    private static void distributeSubGroups(List<Integer> line, float[] center, float[] size, float d) {
        List<Integer> sorted = new ArrayList<>(line);
        sorted.sort(Comparator.comparingDouble(i -> center[i]));
        float totalSize = 0f;
        for (int idx : sorted) totalSize += size[idx];
        float avgSize = totalSize / sorted.size();
        float splitGap = Math.max(28f * d, 0.9f * avgSize);
        float minNetGap = 6f * d;

        int start = 0;
        for (int i = 1; i <= sorted.size(); i++) {
            boolean end = (i == sorted.size());
            if (!end) {
                int prev = sorted.get(i - 1);
                int cur = sorted.get(i);
                float netGap = (center[cur] - size[cur] / 2f) - (center[prev] + size[prev] / 2f);
                if (netGap <= splitGap) continue;
            }
            int count = i - start;
            if (count >= 3) {
                int first = sorted.get(start);
                int last = sorted.get(i - 1);
                float leftEdge = center[first] - size[first] / 2f;
                float rightEdge = center[last] + size[last] / 2f;
                float groupWidths = 0f;
                for (int m = start; m < i; m++) groupWidths += size[sorted.get(m)];
                float netGap = ((rightEdge - leftEdge) - groupWidths) / (count - 1);
                if (netGap >= minNetGap) {
                    float cursor = center[first] + size[first] / 2f;
                    for (int m = start + 1; m < i - 1; m++) {
                        int idx = sorted.get(m);
                        cursor += netGap;
                        center[idx] = cursor + size[idx] / 2f;
                        cursor += size[idx];
                    }
                } else {
                    float mid = (leftEdge + rightEdge) / 2f;
                    float packedSpan = groupWidths + minNetGap * (count - 1);
                    float cursor = mid - packedSpan / 2f;
                    for (int m = start; m < i; m++) {
                        int idx = sorted.get(m);
                        center[idx] = cursor + size[idx] / 2f;
                        cursor += size[idx] + minNetGap;
                    }
                }
            }
            start = i;
        }
    }

    private static boolean hasOverlapOrOutOfBounds(float[] cx, float[] cy, float[] w, float[] h,
                                                     int canvasW, int canvasH, float d) {
        int n = cx.length;
        float margin = 6f * d;
        float minGap = 4f * d;
        for (int i = 0; i < n; i++) {
            float minX = Math.max(NORM_MIN_X * canvasW, margin + w[i] / 2f);
            float maxX = Math.min(NORM_MAX_X * canvasW, canvasW - margin - w[i] / 2f);
            float minY = Math.max(NORM_MIN_Y * canvasH, margin + h[i] / 2f);
            float maxY = Math.min(NORM_MAX_Y * canvasH, canvasH - margin - h[i] / 2f);
            if (minX <= maxX && (cx[i] < minX - 0.1f || cx[i] > maxX + 0.1f)) return true;
            if (minY <= maxY && (cy[i] < minY - 0.1f || cy[i] > maxY + 0.1f)) return true;
        }
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                float needX = (w[i] + w[j]) / 2f + minGap - Math.abs(cx[i] - cx[j]);
                float needY = (h[i] + h[j]) / 2f + minGap - Math.abs(cy[i] - cy[j]);
                if (needX > 0f && needY > 0f) return true;
            }
        }
        return false;
    }

    private static void clampAll(float[] cx, float[] cy, float[] w, float[] h,
                                 int canvasW, int canvasH, float d) {
        for (int i = 0; i < cx.length; i++) {
            clampOne(i, cx, cy, w, h, canvasW, canvasH, d);
        }
    }

    private static void clampOne(int i, float[] cx, float[] cy, float[] w, float[] h,
                                 int canvasW, int canvasH, float d) {
        float margin = 6f * d;
        float minX = Math.max(NORM_MIN_X * canvasW, margin + w[i] / 2f);
        float maxX = Math.min(NORM_MAX_X * canvasW, canvasW - margin - w[i] / 2f);
        float minY = Math.max(NORM_MIN_Y * canvasH, margin + h[i] / 2f);
        float maxY = Math.min(NORM_MAX_Y * canvasH, canvasH - margin - h[i] / 2f);
        cx[i] = minX <= maxX ? clamp(cx[i], minX, maxX) : canvasW / 2f;
        cy[i] = minY <= maxY ? clamp(cy[i], minY, maxY) : canvasH / 2f;
    }

    private static void resolveCollisions(float[] cx, float[] cy, float[] w, float[] h,
                                          int canvasW, int canvasH, float d) {
        int n = cx.length;
        float minGap = 4f * d;
        for (int round = 0; round < MAX_COLLISION_ROUNDS; round++) {
            boolean moved = false;
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) {
                    float dx = cx[j] - cx[i];
                    float dy = cy[j] - cy[i];
                    float needX = (w[i] + w[j]) / 2f + minGap - Math.abs(dx);
                    float needY = (h[i] + h[j]) / 2f + minGap - Math.abs(dy);
                    if (needX > 0f && needY > 0f) {
                        moved = true;
                        if (needX <= needY) {
                            float push = needX / 2f + 0.05f;
                            float sign = dx == 0f ? 1f : Math.signum(dx);
                            cx[i] -= sign * push;
                            cx[j] += sign * push;
                        } else {
                            float push = needY / 2f + 0.05f;
                            float sign = dy == 0f ? 1f : Math.signum(dy);
                            cy[i] -= sign * push;
                            cy[j] += sign * push;
                        }
                        clampOne(i, cx, cy, w, h, canvasW, canvasH, d);
                        clampOne(j, cx, cy, w, h, canvasW, canvasH, d);
                    }
                }
            }
            if (!moved) break;
        }
    }

    private static float medianOfIndices(float[] values, List<Integer> indices) {
        int k = indices.size();
        float[] sorted = new float[k];
        for (int i = 0; i < k; i++) sorted[i] = values[indices.get(i)];
        Arrays.sort(sorted);
        return (k % 2 == 1) ? sorted[k / 2] : (sorted[k / 2 - 1] + sorted[k / 2]) / 2f;
    }

    // 与 FloatingKeymapOverlay.effectiveBaseDp / widgetWidthPx / widgetHeightPx 保持严格一致
    static int effectiveBaseDp(int sizeDp, float scale) {
        int minDp = Math.max(24, Math.round(FloatingKeymapStore.MIN_SIZE_DP * 0.6f));
        int scaled = Math.round(sizeDp * scale);
        return Math.max(minDp, Math.min(FloatingKeymapStore.MAX_SIZE_DP, scaled));
    }

    static int widgetWidthPx(boolean isWheel, int baseDp, float density) {
        float dp = isWheel ? Math.max(20f, Math.round(baseDp * 0.84f)) : baseDp;
        return Math.max(1, Math.round(dp * density));
    }

    static int widgetHeightPx(boolean isWheel, int baseDp, float density, int canvasH) {
        float dp = isWheel ? Math.round(baseDp * 1.95f) : baseDp;
        int px = Math.max(1, Math.round(dp * density));
        if (isWheel && canvasH > 0) {
            px = Math.min(px, Math.max(1, Math.round(canvasH * 0.55f)));
        }
        return px;
    }

    private static int clampSize(int sizeDp) {
        return Math.max(FloatingKeymapStore.MIN_SIZE_DP, Math.min(FloatingKeymapStore.MAX_SIZE_DP, sizeDp));
    }

    private static float sanitizeDensity(float density) {
        return Float.isFinite(density) && density > 0f ? density : 1f;
    }

    private static float round4(float value) {
        return Math.round(value * 10000f) / 10000f;
    }

    private static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) return min;
        return Math.max(min, Math.min(max, value));
    }
}
