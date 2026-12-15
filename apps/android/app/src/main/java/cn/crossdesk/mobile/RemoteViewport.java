package cn.crossdesk.mobile;

/** Geometry shared by the video Surface, cursor and remote pointer input. */
final class RemoteViewport {
    private static final float MAXIMUM_SCALE = 10;
    private static final float MINIMUM_VISIBLE_HEIGHT_FRACTION = .2f;
    private int baseWidth, baseHeight, baseLeft, baseTop, containerWidth, containerHeight;
    private boolean edgePanned;
    private boolean fixedPicture;
    private int keyboardInset;
    private float keyboardMargin, keyboardMouseOffset;
    private float lastInputY = Float.NaN, keyboardAnchorY = Float.NaN, pinchLift = Float.NaN;
    private float pointerInset;
    private float mouseReserveRight, mouseReserveBottom;
    private float scale = 1, offsetX, offsetY;
    private boolean fillScreen;
    private boolean freelyPanned;

    boolean setVirtualMouseReserve(float rightPx, float bottomPx) {
        float nextR = Math.max(0f, rightPx);
        float nextB = Math.max(0f, bottomPx);
        if (mouseReserveRight == nextR && mouseReserveBottom == nextB) return false;
        mouseReserveRight = nextR;
        mouseReserveBottom = nextB;
        constrainOffset();
        return true;
    }

    void setFillScreen(boolean value) {
        fillScreen = value;
    }

    boolean isFillScreen() {
        return fillScreen;
    }

    boolean fit(int width, int height, int videoWidth, int videoHeight) {
        if (width <= 0 || height <= 0 || videoWidth <= 0 || videoHeight <= 0) return false;
        boolean resized = containerWidth > 0 && !isFittedTo(width, height);
        if (resized) clearMouseBarAdjustment();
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
        return resized;
    }

    boolean isFittedTo(int width, int height) {
        return baseWidth > 0 && containerWidth == width && containerHeight == height;
    }

    int baseWidth() { return baseWidth; }
    int baseHeight() { return baseHeight; }
    int fittedRight() { return baseLeft + baseWidth; }
    int fittedBottom() { return baseTop + baseHeight; }
    float scale() { return scale; }
    float offsetX() { return offsetX; }
    float offsetY() { return offsetY + keyboardMouseOffset - keyboardLift(); }
    float width() { return baseWidth * scale; }
    float height() { return baseHeight * scale; }
    float left() { return baseLeft + baseWidth * (1 - scale) / 2 + offsetX(); }
    private float basePictureTop() { return baseTop + baseHeight * (1 - scale) / 2 + offsetY; }
    float top() { return basePictureTop() + keyboardMouseOffset - keyboardLift(); }
    boolean isZoomed() { return scale > 1.001f; }
    boolean canManuallyPan() { return isZoomed() || keyboardInset > 0 && fittedBottom() > visibleHeight(); }
    int visibleHeight() { return Math.max(0, containerHeight - keyboardInset); }
    private boolean canPanForPointer() { return isZoomed() && !fixedPicture; }
    void setFixedPicture(boolean value) {
        fixedPicture = value;
        if (value) clearMouseBarAdjustment();
    }

    void recordPrimaryInput(float y) { lastInputY = y; }

    private float keyboardLift() {
        if (fixedPicture || keyboardInset <= 0) return 0;
        if (!Float.isNaN(pinchLift)) return pinchLift;
        if (Float.isNaN(keyboardAnchorY)) return 0;
        float keyboardTop = visibleHeight();
        float originalY = basePictureTop() + keyboardAnchorY * height();
        if (originalY < keyboardTop) return 0;
        return Math.max(0, originalY - Math.max(0, keyboardTop - keyboardMargin));
    }

    boolean contains(float x, float y) {
        return baseWidth > 0 && baseHeight > 0 &&
            x >= left() && x < left() + width() && y >= top() && y < top() + height();
    }

    float normalizedX(float x) { return clamp((x - left()) / Math.max(1, width()), 0, 1); }
    float normalizedY(float y) { return clamp((y - top()) / Math.max(1, height()), 0, 1); }

    // Move the hot spot into the new bounds while keeping the refitted desktop in place.
    float clampMouseBarX(float x, float maxX) {
        return normalizedX(clamp(left() + x * width(), 0, maxX));
    }

    float clampMouseBarY(float y, float maxY) {
        return normalizedY(clamp(top() + y * height(), 0, maxY));
    }

    // Pan the zoomed desktop just enough to keep the virtual pointer visible.
    void fitMouseBar(float x, float y, float maxX, float maxY) {
        if (!canPanForPointer()) return;
        float startY = basePictureTop() - keyboardLift();
        float px = left() + x * width(), py = startY + y * height();
        offsetX += boundedPan(clamp(px, 0, maxX) - px, left(), width(), containerWidth);
        float adjustment = boundedPan(clamp(py, 0, maxY) - py, startY, height(), containerHeight);
        if (keyboardInset > 0) keyboardMouseOffset = adjustment;
        else offsetY += adjustment;
    }

    void panDesktop(float dx, float dy, float tipX, float tipY) {
        float moveX = clamp(dx, Math.min(0, tipX - left() - width()), Math.max(0, tipX - left()));
        float moveY = clamp(dy, Math.min(0, tipY - top() - height()), Math.max(0, tipY - top()));
        if (moveX == 0 && moveY == 0) return;
        freelyPanned = true;
        panBy(moveX, moveY);
    }

    boolean endFixedPointerPan() {
        if (!freelyPanned) return false;
        resetPan();
        return true;
    }

    void clearMouseBarAdjustment() { keyboardMouseOffset = 0; }

    void zoomBy(float factor, float focusX, float focusY) {
        zoomBy(factor, focusX, focusY, 0, 0);
    }

    /** Keep the point under the old focus under the new one, then clamp once. */
    void zoomBy(float factor, float focusX, float focusY, float shiftX, float shiftY) {
        if (baseWidth == 0 || baseHeight == 0 || !Float.isFinite(factor) || factor <= 0) return;
        if (keyboardInset > 0 && Float.isNaN(pinchLift)) pinchLift = keyboardLift();
        float nextScale = clamp(scale * factor, 1, MAXIMUM_SCALE);
        if (nextScale == 1) { resetTransform(); return; }
        float ratio = nextScale / scale;
        float focusFromCenterX = focusX - (baseLeft + baseWidth / 2f);
        float focusFromCenterY = focusY - (baseTop + baseHeight / 2f + keyboardMouseOffset - keyboardLift());
        offsetX = focusFromCenterX - (focusFromCenterX - offsetX) * ratio + shiftX;
        offsetY = focusFromCenterY - (focusFromCenterY - offsetY) * ratio + shiftY;
        scale = nextScale;
        constrainOffset();
    }

    void panBy(float dx, float dy) {
        if (dx == 0 && dy == 0) return;
        if (keyboardInset > 0) {
            float visibleOffset = offsetY();
            if (isZoomed() && visibleOffset != offsetY) edgePanned = true;
            offsetY = visibleOffset;
            keyboardAnchorY = pinchLift = Float.NaN;
            clearMouseBarAdjustment();
        }
        offsetX += dx;
        offsetY += dy;
        constrainOffset();
    }

    boolean setKeyboardInset(int inset, float margin) {
        if (keyboardInset == inset && keyboardMargin == margin) return false;
        if (keyboardInset == 0 || inset == 0) {
            keyboardAnchorY = inset > 0 ? lastInputY : Float.NaN;
            pinchLift = Float.NaN;
            clearMouseBarAdjustment();
        }
        keyboardInset = inset;
        keyboardMargin = margin;
        constrainOffset();
        return true;
    }

    void panForPointer(float nextX, float nextY, float inset) {
        panForPointer(nextX, nextY, nextY, 0f, inset);
    }

    void panForPointer(float nextX, float nextY, float previousY, float dy, float inset) {
        if (fixedPicture || baseHeight == 0 || containerWidth <= 0) return;
        int visibleHeight = Math.max(0, containerHeight - keyboardInset);
        if (visibleHeight == 0) return;

        // 1x without soft keyboard: if the expanded virtual mouse is active, smoothly shift the desktop
        // left/up to make room for the mouse body near the right/bottom edges, and automatically
        // glide back to centered (0, 0) as the cursor leaves the edge.
        if (!isZoomed() && keyboardInset <= 0) {
            if (mouseReserveRight <= 0f && mouseReserveBottom <= 0f) return;
            float maxShiftLeft = Math.min(mouseReserveRight, containerWidth * 0.45f);
            float maxShiftUp = Math.min(mouseReserveBottom, visibleHeight * 0.45f);
            float idealCx = baseLeft + nextX * baseWidth;
            float idealCy = baseTop + nextY * baseHeight;
            float safeRightEdge = containerWidth - mouseReserveRight;
            float safeBottomEdge = visibleHeight - mouseReserveBottom;
            float targetOffsetX = idealCx > safeRightEdge
                    ? -Math.min(maxShiftLeft, idealCx - safeRightEdge)
                    : 0f;
            float targetOffsetY = idealCy > safeBottomEdge
                    ? -Math.min(maxShiftUp, idealCy - safeBottomEdge)
                    : 0f;
            if (targetOffsetX == offsetX && targetOffsetY == offsetY) return;
            edgePanned = (targetOffsetX != 0f || targetOffsetY != 0f);
            offsetX = targetOffsetX;
            offsetY = targetOffsetY;
            constrainOffset();
            return;
        }

        float panX = 0f;
        float panY = 0f;
        float rightMargin = Math.max(inset, mouseReserveRight);
        float bottomMargin = Math.max(inset, mouseReserveBottom);
        if (isZoomed()) {
            pointerInset = inset;
            panX = followPointerAsymmetric(left() + nextX * width(), containerWidth, inset, rightMargin);
        }
        panY = followPointerAsymmetric(top() + nextY * height(), visibleHeight, inset, bottomMargin);
        if (panX == 0f && panY == 0f) return;
        edgePanned = true;
        panBy(panX, panY);
    }

    private static float followPointerAsymmetric(float position, float length, float startMargin, float endMargin) {
        float low = Math.min(startMargin, length * 0.45f);
        float high = Math.max(low, length - Math.min(endMargin, length * 0.55f));
        return clamp(position, low, high) - position;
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

    // Move only as far as the image extends beyond that side of the video surface.
    private static float boundedPan(float delta, float start, float size, float surfaceSize) {
        return clamp(delta, Math.min(0, surfaceSize - (start + size)), Math.max(0, -start));
    }

    void finishGesture() {
        if (scale > 1 && !isZoomed()) resetTransform();
        if (!Float.isNaN(pinchLift)) {
            pinchLift = Float.NaN;
            keyboardAnchorY = lastInputY;
        }
    }

    void resetTransform() {
        scale = 1;
        resetPan();
    }

    private void resetPan() {
        offsetX = offsetY = 0;
        edgePanned = freelyPanned = false;
        clearMouseBarAdjustment();
    }
    void reset() {
        lastInputY = keyboardAnchorY = pinchLift = Float.NaN;
        resetTransform();
    }

    void constrainOffset() {
        if (freelyPanned) {
            float limitX = (containerWidth + width()) / 2 - 1;
            float limitY = (containerHeight + height()) / 2 - 1;
            offsetX = clamp(offsetX, -limitX, limitX);
            offsetY = clamp(offsetY, -limitY, limitY);
            return;
        }
        float extraLeftShift = (mouseReserveRight > 0f && containerWidth > 0)
                ? Math.min(mouseReserveRight, containerWidth * 0.45f)
                : 0f;
        float extraUpShift = (mouseReserveBottom > 0f && containerHeight > 0)
                ? Math.min(mouseReserveBottom, Math.max(0, containerHeight - keyboardInset) * 0.45f)
                : 0f;
        float halfSpanX = baseWidth * (scale - 1) / 2;
        if (edgePanned && isZoomed()) halfSpanX += pointerInset;
        float minimumX = -halfSpanX - extraLeftShift;
        float maximumX = halfSpanX;
        float halfSpanY = baseHeight * (scale - 1) / 2;
        float minimumY = -halfSpanY - extraUpShift;
        float maximumY = halfSpanY;
        if (!isZoomed() && keyboardInset > 0) {
            minimumY = Math.min(minimumY, Math.min(0, visibleHeight() - fittedBottom()));
            maximumY = 0;
        } else if (edgePanned && keyboardInset > 0) {
            // Reserve 20% of the unobscured height when soft keyboard is open so bottom content
            // remains reachable above the keyboard.
            int availableHeight = Float.isNaN(keyboardAnchorY) ? Math.max(0, containerHeight - keyboardInset) : containerHeight;
            float visibleHeight = Math.min(height(), availableHeight * MINIMUM_VISIBLE_HEIGHT_FRACTION);
            float centerY = baseTop + baseHeight / 2f;
            minimumY = Math.min(minimumY, visibleHeight - centerY - height() / 2);
            maximumY = Math.max(maximumY, availableHeight - visibleHeight - centerY + height() / 2);
        }
        offsetX = clamp(offsetX, minimumX, maximumX);
        offsetY = clamp(offsetY, minimumY, maximumY);
    }

    private static float clamp(float value, float minimum, float maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
