package cn.crossdesk.mobile;

/** Geometry shared by the video Surface, cursor and remote pointer input. */
final class RemoteViewport {
    private static final float MAXIMUM_SCALE = 10;
    private static final float MINIMUM_VISIBLE_HEIGHT_FRACTION = .2f;
    private int baseWidth, baseHeight, baseLeft, baseTop, containerWidth, containerHeight;
    private boolean edgePanned;
    private boolean fixedPicture;
    private int keyboardInset;
    private float pointerInset;
    private float scale = 1, offsetX, offsetY;
    private boolean fillScreen;

    void setFillScreen(boolean value) {
        fillScreen = value;
    }

    boolean isFillScreen() {
        return fillScreen;
    }

    void fit(int width, int height, int videoWidth, int videoHeight) {
        if (width <= 0 || height <= 0 || videoWidth <= 0 || videoHeight <= 0) return;
        containerWidth = width;
        containerHeight = height;
        double fitScale = fillScreen
                ? Math.max((double) width / videoWidth, (double) height / videoHeight)
                : Math.min((double) width / videoWidth, (double) height / videoHeight);
        baseWidth = Math.max(1, (int) (videoWidth * fitScale));
        baseHeight = Math.max(1, (int) (videoHeight * fitScale));
        // Match the integer positioning of Gravity.CENTER, including odd margins.
        baseLeft = (width - baseWidth) / 2;
        baseTop = (height - baseHeight) / 2;
        constrainOffset();
    }

    int baseWidth() { return baseWidth; }
    int baseHeight() { return baseHeight; }
    float scale() { return scale; }
    float offsetX() { return offsetX; }
    float offsetY() { return offsetY; }
    float width() { return baseWidth * scale; }
    float height() { return baseHeight * scale; }
    float left() { return baseLeft + baseWidth * (1 - scale) / 2 + offsetX; }
    float top() { return baseTop + baseHeight * (1 - scale) / 2 + offsetY; }
    boolean isZoomed() { return scale > 1.001f; }
    boolean fixedPicture() { return fixedPicture; }
    void setFixedPicture(boolean value) { fixedPicture = value; }

    boolean contains(float x, float y) {
        return baseWidth > 0 && baseHeight > 0 &&
            x >= left() && x < left() + width() && y >= top() && y < top() + height();
    }

    float normalizedX(float x) { return clamp((x - left()) / Math.max(1, width()), 0, 1); }
    float normalizedY(float y) { return clamp((y - top()) / Math.max(1, height()), 0, 1); }

    // Translate the desktop just enough to keep the hot spot and its attached keys reachable.
    void fitMouseBar(float x, float y, float maxX, float maxY) {
        float px = left() + x * width(), py = top() + y * height();
        offsetX += clamp(px, 0, maxX) - px;
        offsetY += clamp(py, 0, maxY) - py;
    }

    void zoomBy(float factor, float focusX, float focusY) {
        if (baseWidth == 0 || baseHeight == 0 || !Float.isFinite(factor) || factor <= 0) return;
        float nextScale = clamp(scale * factor, 1, MAXIMUM_SCALE);
        // Returning to fit must clear cursor-edge panning too, including a
        // pinch that starts at 1x with an already shifted image.
        if (nextScale == 1) { reset(); return; }
        float ratio = nextScale / scale;
        float focusFromCenterX = focusX - (baseLeft + baseWidth / 2f);
        float focusFromCenterY = focusY - (baseTop + baseHeight / 2f);
        offsetX = focusFromCenterX - (focusFromCenterX - offsetX) * ratio;
        offsetY = focusFromCenterY - (focusFromCenterY - offsetY) * ratio;
        scale = nextScale;
        constrainOffset();
    }

    void panBy(float dx, float dy) {
        offsetX += dx;
        offsetY += dy;
        constrainOffset();
    }

    boolean setKeyboardInset(int inset) {
        if (keyboardInset == inset) return false;
        keyboardInset = inset;
        constrainOffset();
        return true;
    }

    void panForPointer(float nextX, float nextY, float previousY, float dy, float inset) {
        if (fixedPicture || baseHeight == 0) return;
        // At 1x without a soft keyboard, keep the desktop strictly centered so pushing the cursor
        // into the top/bottom edge never shoves the screen off-center into black letterbox space.
        if (!isZoomed() && keyboardInset <= 0) return;
        int visibleHeight = Math.max(0, containerHeight - keyboardInset);
        if (visibleHeight == 0) return;
        float panX = 0f;
        float panY = 0f;
        if (isZoomed()) {
            pointerInset = inset;
            panX = followPointer(left() + nextX * width(), containerWidth, inset);
        }
        panY = followPointer(top() + nextY * height(), visibleHeight, inset);
        if (panX == 0f && panY == 0f) return;
        edgePanned = true;
        panBy(panX, panY);
    }

    boolean panForAbsolutePointer(float x, float y, float inset) {
        int visibleHeight = containerHeight - keyboardInset;
        if (fixedPicture || visibleHeight <= 0 || containerWidth <= 0 || !contains(x, y)) return false;
        if (!isZoomed() && keyboardInset <= 0) return false;
        if (y < 0 || y >= visibleHeight) return false;
        float panX = 0f;
        if (isZoomed() && x >= 0 && x < containerWidth) {
            pointerInset = inset;
            panX = clamp(followPointer(x, containerWidth, inset),
                    Math.min(0, containerWidth - left() - width()), Math.max(0, -left()));
        }
        // Reveal hidden content before mapping this surface position to the remote desktop.
        float panY = clamp(followPointer(y, visibleHeight, inset),
            Math.min(0, visibleHeight - top() - height()), Math.max(0, -top()));
        if (panX == 0 && panY == 0) return false;
        edgePanned = true;
        panBy(panX, panY);
        return true;
    }

    // Keep room for the cursor glyph when its hotspot reaches a screen edge.
    private static float followPointer(float position, float length, float inset) {
        float margin = Math.min(inset, length / 2);
        return clamp(position, margin, length - margin) - position;
    }

    // Continuing outward at the vertical image edge can also pan the image at 1x.
    private static float pointerOverflow(float position, float delta, float low, float high) {
        if (delta > 0) return Math.min(delta, Math.max(0, position + delta - high));
        if (delta < 0) return Math.max(delta, Math.min(0, position + delta - low));
        return 0;
    }

    void finishGesture() {
        // Ordinary pointer gestures at 1x retain edge panning. Only a zoom
        // snapping back to its minimum restores the complete centered image.
        if (scale > 1 && !isZoomed()) reset();
    }

    void reset() { scale = 1; offsetX = offsetY = 0; edgePanned = false; }

    void constrainOffset() {
        float maximumX = baseWidth * (scale - 1) / 2;
        float minimumY = -baseHeight * (scale - 1) / 2;
        float maximumY = -minimumY;
        if (edgePanned && keyboardInset > 0) {
            // Reserve 20% of the unobscured height when soft keyboard is open so bottom content
            // remains reachable above the keyboard.
            int availableHeight = Math.max(0, containerHeight - keyboardInset);
            float visibleHeight = Math.min(height(), availableHeight * MINIMUM_VISIBLE_HEIGHT_FRACTION);
            float centerY = baseTop + baseHeight / 2f;
            minimumY = visibleHeight - centerY - height() / 2;
            maximumY = availableHeight - visibleHeight - centerY + height() / 2;
        }
        offsetX = clamp(offsetX, -maximumX, maximumX);
        offsetY = clamp(offsetY, minimumY, maximumY);
    }

    private static float clamp(float value, float minimum, float maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
