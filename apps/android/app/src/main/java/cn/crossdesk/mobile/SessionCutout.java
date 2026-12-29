package cn.crossdesk.mobile;

import java.util.List;

/** 会话坐标系内的摄像头挖孔区域（已含少量安全留白）。 */
record SessionCutout(int left, int top, int right, int bottom) {
    // 尽量保留用户请求的纵向位置；当边缘快捷栏与摄像头重叠时，最近的可用位置
    // 必须紧贴某个挖孔的上沿或下沿。
    static int orbTop(List<SessionCutout> cutouts, int x, int y, int width, int height,
                      int minTop, int maxTop) {
        if (fits(cutouts, x, y, width, height)) return y;
        int best = -1;
        for (SessionCutout cutout : cutouts) {
            for (int candidate : new int[]{cutout.top - height, cutout.bottom}) {
                if (candidate < minTop || candidate > maxTop) continue;
                if (best >= 0 && Math.abs(candidate - y) >= Math.abs(best - y)) continue;
                if (fits(cutouts, x, candidate, width, height)) best = candidate;
            }
        }
        return best; // 纵向没有空位时退回安全区域。
    }

    private static boolean fits(List<SessionCutout> cutouts, int x, int y, int width, int height) {
        for (SessionCutout cutout : cutouts) {
            if (x < cutout.right && x + width > cutout.left &&
                    y < cutout.bottom && y + height > cutout.top) return false;
        }
        return true;
    }
}
