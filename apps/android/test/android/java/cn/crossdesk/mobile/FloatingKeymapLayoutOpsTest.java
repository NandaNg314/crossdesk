package cn.crossdesk.mobile;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** 悬浮按键自动对齐与统一大小算法回归测试。 */
@RunWith(AndroidJUnit4.class)
public class FloatingKeymapLayoutOpsTest {
    private static FloatingKeymapStore.Widget btn(String id, float x, float y, int sizeDp) {
        return new FloatingKeymapStore.Widget(
                id, FloatingKeymapStore.WidgetType.SINGLE_KEY, id, 'A', null, x, y, sizeDp, 0.8f);
    }

    private static FloatingKeymapStore.Widget wheel(String id, float x, float y, int sizeDp) {
        return new FloatingKeymapStore.Widget(
                id, FloatingKeymapStore.WidgetType.SCROLL_WHEEL, id, 0, null, x, y, sizeDp, 0.8f);
    }

    @Test public void autoAlignHandlesEmptyAndInvalidCanvas() {
        List<FloatingKeymapStore.Widget> empty = new ArrayList<>();
        assertEquals(0, FloatingKeymapLayoutOps.autoAlign(empty, 800, 400, 1f));
        List<FloatingKeymapStore.Widget> one = Arrays.asList(btn("a", 0.5f, 0.5f, 48));
        assertEquals(0, FloatingKeymapLayoutOps.autoAlign(one, 0, 400, 1f));
        assertEquals(0, FloatingKeymapLayoutOps.autoAlign(one, 800, -1, 1f));
    }

    @Test public void autoAlignClustersRowAndDistributesSubGroup() {
        // 同一行附近 3 个按钮（Y 微偏，X 间距不均）
        FloatingKeymapStore.Widget a = btn("a", 0.20f, 0.49f, 48);
        FloatingKeymapStore.Widget b = btn("b", 0.27f, 0.51f, 48);
        FloatingKeymapStore.Widget c = btn("c", 0.40f, 0.50f, 48);
        List<FloatingKeymapStore.Widget> list = Arrays.asList(a, b, c);

        int changed = FloatingKeymapLayoutOps.autoAlign(list, 1000, 500, 1f);
        assertTrue(changed >= 2);
        // 距 H/2 (250) <= 8px，应吸附至 0.5000
        assertEquals(0.5f, a.normY, 0.0005f);
        assertEquals(0.5f, b.normY, 0.0005f);
        assertEquals(0.5f, c.normY, 0.0005f);
        // 首尾锚定不动，中间 b 等距居中
        assertEquals(0.20f, a.normX, 0.0005f);
        assertEquals(0.40f, c.normX, 0.0005f);
        assertEquals(0.30f, b.normX, 0.001f);
    }

    @Test public void autoAlignClustersColumnAndSeparatesOverlap() {
        FloatingKeymapStore.Widget a = btn("a", 0.12f, 0.30f, 48);
        FloatingKeymapStore.Widget b = btn("b", 0.125f, 0.32f, 48); // 故意重叠
        List<FloatingKeymapStore.Widget> list = Arrays.asList(a, b);

        int changed = FloatingKeymapLayoutOps.autoAlign(list, 1000, 500, 1f);
        assertTrue(changed > 0);
        // 同一列对齐
        assertEquals(a.normX, b.normX, 0.0005f);
        // 推开后净距 >= 4dp
        float gap = Math.abs(b.normY - a.normY) * 500f - 48f;
        assertTrue("Expected gap >= 4, got " + gap, gap >= 3.8f);
    }

    @Test public void unifySizesUsesSelectedOrModeAndFallback() {
        FloatingKeymapStore.Widget a = btn("a", 0.15f, 0.30f, 44);
        FloatingKeymapStore.Widget b = btn("b", 0.30f, 0.30f, 52);
        FloatingKeymapStore.Widget c = btn("c", 0.45f, 0.30f, 52);
        FloatingKeymapStore.Widget w = wheel("w", 0.85f, 0.50f, 40);
        List<FloatingKeymapStore.Widget> list = Arrays.asList(a, b, c, w);

        // 选中滚轮（仅 1 个），回退对 STANDARD_BUTTON 执行众数统一（52）
        int changedFallback = FloatingKeymapLayoutOps.unifySizes(list, "w", 1000, 500, 1f);
        assertEquals(1, changedFallback);
        assertEquals(52, a.sizeDp);
        assertEquals(52, b.sizeDp);
        assertEquals(52, c.sizeDp);
        assertEquals(40, w.sizeDp);

        // 选中 a，改大小后再统一
        a.sizeDp = 60;
        int changedSelected = FloatingKeymapLayoutOps.unifySizes(list, "a", 1000, 500, 1f);
        assertEquals(2, changedSelected);
        assertEquals(60, a.sizeDp);
        assertEquals(60, b.sizeDp);
        assertEquals(60, c.sizeDp);
        assertEquals(40, w.sizeDp);
    }

    @Test public void unifySizesRoundsUniqueMedianToEvenAndPushesOverlap() {
        FloatingKeymapStore.Widget a = btn("a", 0.30f, 0.50f, 40);
        FloatingKeymapStore.Widget b = btn("b", 0.35f, 0.50f, 45);
        FloatingKeymapStore.Widget c = btn("c", 0.40f, 0.50f, 52);
        FloatingKeymapStore.Widget d = btn("d", 0.65f, 0.50f, 60);
        List<FloatingKeymapStore.Widget> list = Arrays.asList(a, b, c, d);

        // 尺寸 {40, 45, 52, 60} 互不相同，中位数 48.5 向偶数圆整 -> 48
        int changed = FloatingKeymapLayoutOps.unifySizes(list, null, 1000, 500, 1f);
        assertTrue(changed >= 3);
        assertEquals(48, a.sizeDp);
        assertEquals(48, b.sizeDp);
        assertEquals(48, c.sizeDp);
        assertEquals(48, d.sizeDp);
        // 放大后原本挤在 50px 中心距的按钮必须被推开保持 >= 4px 净距
        float gapAB = Math.abs(b.normX - a.normX) * 1000f - 48f;
        assertTrue("Expected gapAB >= 4, got " + gapAB, gapAB >= 3.8f);
    }
}
