package cn.crossdesk.mobile;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.PointerIcon;

/** The native bridge supplies source pixels per dp of the displayed cursor. */
final class RemoteCursorBitmap {
    private final Bitmap pixels;
    private final int hotX, hotY;
    private final float scale;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF bounds = new RectF();
    private PointerIcon icon;
    private int iconWidth, iconHeight;

    RemoteCursorBitmap(int[] colors, int width, int height, int hotX, int hotY, float scale) {
        if (colors == null || width <= 0 || height <= 0 || (long) width * height > colors.length) {
            throw new IllegalArgumentException("Invalid cursor bitmap");
        }
        pixels = Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888);
        this.hotX = Math.max(0, Math.min(width - 1, hotX));
        this.hotY = Math.max(0, Math.min(height - 1, hotY));
        this.scale = Float.isFinite(scale) && scale > 0f ? scale : 1f;
    }

    void draw(Canvas canvas, float x, float y, float density) {
        float factor = density / scale;
        if (!Float.isFinite(factor) || factor <= 0f) factor = 1f;
        paint.setFilterBitmap(factor != 1f);
        float left = x - hotX * factor, top = y - hotY * factor;
        bounds.set(left, top, left + pixels.getWidth() * factor, top + pixels.getHeight() * factor);
        canvas.drawBitmap(pixels, null, bounds, paint);
    }

    PointerIcon pointerIcon(float density) {
        float factor = density / scale;
        if (!Float.isFinite(factor) || factor <= 0f) factor = 1f;
        int w = Math.max(1, Math.min(512, Math.round(pixels.getWidth() * factor)));
        int h = Math.max(1, Math.min(512, Math.round(pixels.getHeight() * factor)));
        if (icon != null && w == iconWidth && h == iconHeight) return icon;
        Bitmap bitmap = Bitmap.createScaledBitmap(pixels, w, h, true);
        // The wire permits a hotspot on the trailing edge. Android requires
        // the native pointer hotspot to be strictly inside its bitmap.
        float hotX = Math.max(0f, Math.min(Math.nextDown((float) w), (float) this.hotX * w / pixels.getWidth()));
        float hotY = Math.max(0f, Math.min(Math.nextDown((float) h), (float) this.hotY * h / pixels.getHeight()));
        PointerIcon created;
        try {
            created = PointerIcon.create(bitmap, hotX, hotY);
        } catch (RuntimeException ignored) {
            return null;
        }
        icon = created;
        iconWidth = w;
        iconHeight = h;
        return icon;
    }
}
