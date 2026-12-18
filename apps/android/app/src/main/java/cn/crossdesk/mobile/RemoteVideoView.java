package cn.crossdesk.mobile;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

@SuppressLint("ViewConstructor") // Constructed only with a live session, never from XML.
final class RemoteVideoView extends FrameLayout implements SurfaceHolder.Callback {
    interface CursorPositionListener {
        void onCursorPositionChanged(float screenX, float screenY, boolean fromScreenTouch);
    }

    private static final long LONG_PRESS_TIMEOUT_MS = 430L;
    private static final long DOUBLE_TAP_WINDOW_MS = 280L;
    private static final long TWO_FINGER_TAP_MAX_TOTAL_MS = 280L;
    private static final long TWO_FINGER_TAP_MAX_PAIR_MS = 260L;
    private static final long DIRECT_CURSOR_HIDE_DELAY_MS = 1200L;
    private static final long CLICK_PULSE_MS = 150L;
    private static final float EDGE_FOLLOW_INSET_DP = 36f;
    private static final float SURFACE_EDGE_GLIDE_ZONE_DP = 22f;
    private static final float SURFACE_EDGE_GLIDE_MIN_TRAVEL_DP = 10f;
    private static final float SURFACE_EDGE_GLIDE_DP_PER_MS = 0.62f;

    private final SurfaceView video;
    private final Cursor cursor;
    interface Session {
        boolean supportsNativeTouch();
        default boolean supportsNativePen() { return false; }
        default void pen(float[] point) {}
        boolean supportsRelativeMouse();
        default RemoteMouseInput.WheelBackend wheelBackend() { return RemoteMouseInput.WheelBackend.DEFAULT; }
        void pointer(float x, float y, int flag, int wheel);
        default void releaseCompatibilityClick(float x, float y) { pointer(x, y, 2, 0); }
        default void pointerRelative(int flag, float dx, float dy, int wheel) {}
        void surface(Surface surface);
        void touch(float[] points);
        // dev 分支的查看模式由真实会话提供；测试替身未实现时按可控制处理。
        default boolean isViewOnly() { return false; }
    }
    private final Session session;
    final RemoteMouseInput mouseInput;
    java.util.function.IntConsumer videoBottomChanged;
    Runnable remoteFocusChanged;
    CursorPositionListener cursorPositionListener;

    void setCursor(int shape, RemoteCursorBitmap bitmap) {}

    private Surface activeSurface;
    private int streamFrameRate;

    void setStreamFrameRate(int fps) {
        int clamped = Math.max(0, Math.min(240, fps));
        if (streamFrameRate == clamped) return;
        streamFrameRate = clamped;
        applySurfaceFrameRate();
    }

    private void applySurfaceFrameRate() {
        Surface surface = activeSurface;
        if (surface == null || !surface.isValid() || Build.VERSION.SDK_INT < 30) return;
        float rate = streamFrameRate > 0 ? (float) streamFrameRate : 0f;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                surface.setFrameRate(rate,
                        rate > 0f ? Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                                : Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
            } else {
                surface.setFrameRate(rate,
                        rate > 0f ? Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                                : Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
            }
        } catch (RuntimeException ignored) {
            // Some vendor ROMs reject frame-rate hints during transient surface handoffs.
        }
    }

    void refreshCursorVisibility() { cursor.invalidate(); }

    void inputDeviceRemoved(int id) {
        if (penDevice == id) cancelPen();
        mouseInput.backButtonUp(id);
        releaseMouse();
    }

    void setFixedPicture(boolean value) { viewport.setFixedPicture(value); }

    void setFixedMousePointer(boolean value) {}

    void setInvertWheel(boolean value) {}

    void setHostCursor(int display, float hostX, float hostY) {}

    boolean toggleGameMouse() { return false; }

    boolean gameMouseEvent(MotionEvent event) { return false; }

    void setVirtualMouseReserve(float rightPx, float bottomPx) {
        if (!viewport.setVirtualMouseReserve(rightPx, bottomPx)) return;
        if (viewport.width() > 0 && viewport.height() > 0) {
            viewport.panForPointer(x, y, y, 0f, EDGE_FOLLOW_INSET_DP * density);
            applyViewport();
        }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;
    private final float touchSlopPx;
    private final float pinchSlop;
    private final float doubleTapSlopPx;
    private final float tapDragSlopPx;
    private final float twoFingerTapSlopPx;
    private static final int NO_MOUSE = Integer.MIN_VALUE;
    private int penPointer = -1, penDevice = NO_MOUSE;
    private boolean nativePenStroke;
    private final java.util.HashSet<Integer> contacts = new java.util.HashSet<>();
    private boolean nativeTouch, gameMode;
    private final RemoteViewport viewport = new RemoteViewport();
    private final RemoteViewport pictureInPictureViewport = new RemoteViewport();
    private final PointerBallistics.ScrollAccumulator scrollAccumulator = new PointerBallistics.ScrollAccumulator();
    private final PointerBallistics.ScrollAccumulator hardwareWheelAccumulator = new PointerBallistics.ScrollAccumulator();

    private boolean pictureInPicture;
    private boolean sessionGestureExclusion;
    private int frameWidth = 16, frameHeight = 9;
    private float x = .5f, y = .5f;
    private boolean dragging, twoFinger, relative = true, pinching, viewportPanActive, viewOnly;
    private boolean forceCursorVisible;
    private boolean hardwareHovering;
    private int hardwareButtonState;

    private float pointerSensitivity = PointerBallistics.DEFAULT_SENSITIVITY;
    private boolean pointerAcceleration = PointerBallistics.DEFAULT_ACCELERATION;
    private boolean naturalScroll = PointerBallistics.DEFAULT_NATURAL_SCROLL;

    // Single-finger & tap-to-drag state
    private float downX, downY, lastX, lastY;
    private long downTimeMs, lastMoveTimeMs;
    private boolean relativeMoveUnlocked;
    private boolean directTouchValid;
    private boolean longPressTriggered;
    private boolean tapDragCandidate;
    private long lastSingleTapUpTimeMs;
    private float lastSingleTapX, lastSingleTapY;

    // Two-finger scroll / pinch / right-click tap state
    private float twoFingerX, twoFingerY, pinchSpan;
    private boolean twoFingerScrolling;
    private boolean twoFingerTapCandidate;
    private int maxPointersInGesture;
    private long twoFingerDownTimeMs;
    private float p0StartX, p0StartY, p1StartX, p1StartY;
    private float twoFingerStartMidX, twoFingerStartMidY;

    private long touchRevision;
    private boolean suppressPointerGesture;

    // Cursor visibility & click feedback state
    private float cursorAlpha = 1f;
    private long clickPulseUntilMs;
    private ValueAnimator cursorFadeAnimator;

    // Edge auto-glide when finger hits physical bezel during drag or zoomed trackpad movement
    private boolean surfaceEdgeGlideActive;
    private float surfaceEdgeGlideVx, surfaceEdgeGlideVy;
    private long surfaceEdgeGlideLastMs;
    private final Runnable surfaceEdgeGlideTick = new Runnable() {
        @Override public void run() {
            if (!surfaceEdgeGlideActive || viewOnly || pictureInPicture || twoFinger || !isAttachedToWindow()) {
                surfaceEdgeGlideActive = false;
                return;
            }
            long now = SystemClock.uptimeMillis();
            long dt = Math.max(8L, Math.min(32L, now - surfaceEdgeGlideLastMs));
            surfaceEdgeGlideLastMs = now;
            float stepBase = SURFACE_EDGE_GLIDE_DP_PER_MS * density * dt;
            float dx = surfaceEdgeGlideVx * stepBase;
            float dy = surfaceEdgeGlideVy * stepBase;
            if (dx != 0f || dy != 0f) {
                moveRelativeBallistic(dx, dy, dt, true);
            }
            postOnAnimation(this);
        }
    };

    private final Runnable longPressRunnable = this::handleLongPressTimeout;
    private final Runnable autoHideCursorRunnable = this::fadeOutDirectCursor;
    RemoteVideoView(Context context, NativeSession session) {
        this(context, new Session() {
            @Override public boolean supportsNativeTouch() { return session.supportsNativeTouch(); }
            @Override public boolean supportsNativePen() { return session.supportsNativePen(); }
            @Override public void pen(float[] point) { session.touch(point, true); }
            @Override public boolean supportsRelativeMouse() { return session.supportsRelativeMouse(); }
            @Override public RemoteMouseInput.WheelBackend wheelBackend() { return session.wheelBackend(); }
            @Override public void pointer(float x, float y, int flag, int wheel) { session.pointer(x, y, flag, wheel, false); }
            @Override public void releaseCompatibilityClick(float x, float y) { session.pointer(x, y, 2, 0, true); }
            @Override public void pointerRelative(int flag, float dx, float dy, int wheel) { session.pointerRelative(flag, dx, dy, wheel); }
            @Override public void surface(Surface surface) { session.surface(surface); }
            @Override public void touch(float[] points) { session.touch(points, false); }
            @Override public boolean isViewOnly() { return session.isViewOnly(); }
        }, HuaweiHonorInputCompat.isSupportedDevice());
    }
    RemoteVideoView(Context context, Session session) {
        this(context, session, false);
    }

    RemoteVideoView(Context context, Session session, boolean synthesizedWheelEnabled) {
        super(context);
        this.session = session;
        density = context.getResources().getDisplayMetrics().density;
        ViewConfiguration vc = ViewConfiguration.get(context);
        touchSlopPx = vc.getScaledTouchSlop();
        pinchSlop = touchSlopPx * 0.5f;
        doubleTapSlopPx = Math.max(touchSlopPx * 3f, 36f * density);
        tapDragSlopPx = Math.max(3.5f * density, touchSlopPx * 0.45f);
        twoFingerTapSlopPx = 10f * density;

        reloadMousePreferences(context.getSharedPreferences("settings", Context.MODE_PRIVATE));
        mouseInput = new RemoteMouseInput(this::sendMouse);
        mouseInput.relativeMotion = (dx, dy, dtMs) -> moveRelativeBallistic(dx, dy, dtMs, false);
        mouseInput.directPixelMotion = this::moveDirectScreenDelta;

        setBackgroundColor(Color.BLACK);
        video = new SurfaceView(context);
        video.getHolder().addCallback(this);
        addView(video, new LayoutParams(1, 1, Gravity.CENTER));
        cursor = new Cursor(context);
        // Keep input in container coordinates so transforms never move its hit area.
        addView(cursor, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        mouseInput.buttonStateChanged = () -> {
            onPointerActivity();
            cursor.invalidate();
        };

        cursor.setOnHoverListener((v, event) -> handleHover(event));
        cursor.setOnGenericMotionListener((v, event) -> handleGenericMotion(event));
        setContentDescription(L10n.tr("远程桌面：轻触点击，拖动移动，长按或双指轻点右键，双指捏合缩放，放大后双指拖动画面，原始比例下双指上下滑动滚动"));
    }

    private void handleLongPressTimeout() {
        if (viewOnly || twoFinger || dragging || tapDragCandidate || longPressTriggered || suppressPointerGesture()) {
            return;
        }
        if (!relative) {
            if (!directTouchValid || !containsWithEdgeTolerance(downX, downY)) return;
            x = viewport.normalizedX(downX);
            y = viewport.normalizedY(downY);
            mouseInput.move(x, y);
            notifyCursorPosition(true);
        }
        longPressTriggered = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        pulseCursor();
        click(3, 4);
        onPointerActivity();
    }

    void reloadMousePreferences(SharedPreferences prefs) {
        pointerSensitivity = PointerBallistics.loadSensitivity(prefs);
        pointerAcceleration = PointerBallistics.loadAcceleration(prefs);
        naturalScroll = PointerBallistics.loadNaturalScroll(prefs);
    }

    void setFillScreen(boolean value) {
        if (viewport.isFillScreen() == value) return;
        viewport.setFillScreen(value);
        viewport.reset();
        fit();
    }

    void setRelative(boolean value) {
        releaseMouse();
        relative = value;
        lastSingleTapUpTimeMs = 0L;
        if (relative || forceCursorVisible || hardwareHovering) {
            showCursorImmediately();
        } else {
            scheduleDirectCursorHide(260L);
        }
        notifyCursorPosition(false);
    }

    void setForceCursorVisible(boolean value) {
        if (forceCursorVisible == value) return;
        forceCursorVisible = value;
        if (relative || forceCursorVisible || hardwareHovering) {
            showCursorImmediately();
        } else {
            scheduleDirectCursorHide(DIRECT_CURSOR_HIDE_DELAY_MS);
        }
    }

    float cursorScreenX() {
        return viewport.left() + x * viewport.width();
    }

    float cursorScreenY() {
        return viewport.top() + y * viewport.height();
    }

    /** Moves the remote cursor to match a screen-space point (e.g. when expanding the virtual mouse at a new spot). */
    void moveCursorToScreenPosition(float px, float py) {
        if (viewOnly || viewport.width() <= 0 || viewport.height() <= 0) return;
        if (!Float.isFinite(px) || !Float.isFinite(py)) return;
        x = viewport.normalizedX(px);
        y = viewport.normalizedY(py);
        mouseInput.move(x, y);
        notifyCursorPosition(false);
        onPointerActivity();
    }

    boolean isViewOnly() { return viewOnly || session.isViewOnly(); }

    void setViewOnly(boolean value) {
        if (viewOnly == value) return;
        releaseMouse();
        viewOnly = value;
        updateGestureExclusion();
        cursor.invalidate();
    }

    void setPictureInPicture(boolean value) {
        if (pictureInPicture == value) return;
        releaseMouse();
        pictureInPicture = value;
        updateGestureExclusion();
        cursor.setVisibility(value ? GONE : VISIBLE);
        fit();
    }

    Rect pictureInPictureBounds() {
        Rect bounds = new Rect();
        video.getGlobalVisibleRect(bounds);
        return bounds;
    }

    void releaseMouse() {
        cancelTimers();
        cancelPen();
        cancelContacts();
        syncHardwareMouseButtons(0);
        mouseInput.releaseAll();
        dragging = false;
        tapDragCandidate = false;
        twoFingerTapCandidate = false;
        twoFingerScrolling = false;
        scrollAccumulator.reset();
        hardwareWheelAccumulator.reset();
        suppressPointerGesture = true;
    }

    private void cancelTimers() {
        handler.removeCallbacks(longPressRunnable);
        stopSurfaceEdgeGlide();
    }

    private void stopSurfaceEdgeGlide() {
        if (surfaceEdgeGlideActive) {
            surfaceEdgeGlideActive = false;
            removeCallbacks(surfaceEdgeGlideTick);
        }
        surfaceEdgeGlideVx = 0f;
        surfaceEdgeGlideVy = 0f;
    }

    private void updateSurfaceEdgeGlide(float px, float py) {
        if (viewOnly || pictureInPicture || twoFinger || !(dragging || mouseInput.hasVirtualButton() || viewport.isZoomed())) {
            stopSurfaceEdgeGlide();
            return;
        }
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            stopSurfaceEdgeGlide();
            return;
        }
        float minTravelPx = SURFACE_EDGE_GLIDE_MIN_TRAVEL_DP * density;
        if (Math.hypot(px - downX, py - downY) < minTravelPx) {
            stopSurfaceEdgeGlide();
            return;
        }
        float zonePx = SURFACE_EDGE_GLIDE_ZONE_DP * density;
        float vx = 0f;
        float vy = 0f;
        if (px <= zonePx && (px - downX) < -minTravelPx * 0.35f) {
            float depth = Math.max(0f, Math.min(1f, (zonePx - Math.max(0f, px)) / zonePx));
            vx = -(0.22f + 0.78f * depth * depth);
        } else if (px >= w - zonePx && (px - downX) > minTravelPx * 0.35f) {
            float depth = Math.max(0f, Math.min(1f, (Math.min(w, px) - (w - zonePx)) / zonePx));
            vx = (0.22f + 0.78f * depth * depth);
        }
        if (py <= zonePx && (py - downY) < -minTravelPx * 0.35f) {
            float depth = Math.max(0f, Math.min(1f, (zonePx - Math.max(0f, py)) / zonePx));
            vy = -(0.22f + 0.78f * depth * depth);
        } else if (py >= h - zonePx && (py - downY) > minTravelPx * 0.35f) {
            float depth = Math.max(0f, Math.min(1f, (Math.min(h, py) - (h - zonePx)) / zonePx));
            vy = (0.22f + 0.78f * depth * depth);
        }
        if (vx == 0f && vy == 0f) {
            stopSurfaceEdgeGlide();
            return;
        }
        surfaceEdgeGlideVx = vx;
        surfaceEdgeGlideVy = vy;
        if (!surfaceEdgeGlideActive) {
            surfaceEdgeGlideActive = true;
            surfaceEdgeGlideLastMs = SystemClock.uptimeMillis();
            postOnAnimation(surfaceEdgeGlideTick);
        }
    }

    private boolean suppressPointerGesture() {
        return suppressPointerGesture || mouseInput.hasVirtualButton() || touchRevision != mouseInput.revision();
    }

    void videoSize(int width, int height, int display) {
        videoSize(width, height);
    }

    void videoSize(int width, int height) {
        if (width <= 0 || height <= 0) return;
        frameWidth = width;
        frameHeight = height;
        fit();
    }
    void resetViewport() {
        releaseMouse();
        viewport.reset();
        applyViewport();
    }

    void setKeyboardInset(int inset) {
        if (viewport.setKeyboardInset(inset, 18f * density)) applyViewport();
    }

    static Rect previewCrop(int width, int height) {
        int w = width, h = height;
        if ((long) width * RemotePreviewStore.HEIGHT > (long) height * RemotePreviewStore.WIDTH)
            w = Math.max(1, height * RemotePreviewStore.WIDTH / RemotePreviewStore.HEIGHT);
        else
            h = Math.max(1, width * RemotePreviewStore.HEIGHT / RemotePreviewStore.WIDTH);
        return new Rect((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2);
    }

    void capturePreview(Consumer<Bitmap> completion) {
        // Copy only the decoded-video Surface, excluding cursor, controls, keyboard and black margins.
        if (!isAttachedToWindow() || !video.getHolder().getSurface().isValid()) {
            completion.accept(null);
            return;
        }
        Bitmap image = Bitmap.createBitmap(RemotePreviewStore.WIDTH, RemotePreviewStore.HEIGHT, Bitmap.Config.ARGB_8888);
        try {
            PixelCopy.request(video.getHolder().getSurface(), previewCrop(frameWidth, frameHeight), image, result -> {
                if (result == PixelCopy.SUCCESS) completion.accept(image);
                else { image.recycle(); completion.accept(null); }
            }, new Handler(Looper.getMainLooper()));
        } catch (IllegalArgumentException error) {
            image.recycle();
            completion.accept(null);
        }
    }

    private void fit() {
        if (getWidth() == 0 || getHeight() == 0) return;
        RemoteViewport active = pictureInPicture ? pictureInPictureViewport : viewport;
        active.fit(getWidth(), getHeight(), frameWidth, frameHeight);
        video.setLayoutParams(new LayoutParams(active.baseWidth(), active.baseHeight(), Gravity.CENTER));
        applyViewport();
    }

    private void applyViewport() {
        // Transform the existing Surface without enlarging its decoder buffers.
        RemoteViewport active = pictureInPicture ? pictureInPictureViewport : viewport;
        video.setScaleX(active.scale());
        video.setScaleY(active.scale());
        video.setTranslationX(active.offsetX());
        video.setTranslationY(active.offsetY());
        mouseInput.viewportWidth = active.width();
        mouseInput.viewportHeight = active.height();
        if (videoBottomChanged != null) videoBottomChanged.accept(Math.round(active.top() + active.height()));
        notifyCursorPosition(false);
        cursor.invalidate();
    }

    private void sendMouse(float x, float y, int flag, int wheel, boolean clickRelease) {
        if (isViewOnly()) return;
        this.x = x;
        this.y = y;
        if (flag == 1) viewport.recordPrimaryInput(y);
        if ((flag == 1 || flag == 3 || flag == 5) && remoteFocusChanged != null) {
            remoteFocusChanged.run();
        }
        if (flag >= 1 && flag <= 6) {
            pulseCursor();
        }
        if (clickRelease && flag == 2) session.releaseCompatibilityClick(x, y);
        else session.pointer(x, y, flag, wheel);
        cursor.invalidate();
    }

    private void notifyCursorPosition(boolean fromScreenTouch) {
        if (cursorPositionListener != null && viewport.width() > 0 && viewport.height() > 0) {
            cursorPositionListener.onCursorPositionChanged(cursorScreenX(), cursorScreenY(), fromScreenTouch);
        }
    }

    private void showCursorImmediately() {
        handler.removeCallbacks(autoHideCursorRunnable);
        if (cursorFadeAnimator != null) {
            cursorFadeAnimator.cancel();
            cursorFadeAnimator = null;
        }
        if (cursorAlpha != 1f) {
            cursorAlpha = 1f;
            cursor.invalidate();
        }
    }

    private void scheduleDirectCursorHide(long delayMs) {
        handler.removeCallbacks(autoHideCursorRunnable);
        if (relative || forceCursorVisible || hardwareHovering || dragging
                || mouseInput.hasAnyButton() || hardwareButtonState != 0) {
            showCursorImmediately();
            return;
        }
        handler.postDelayed(autoHideCursorRunnable, delayMs);
    }

    private void fadeOutDirectCursor() {
        if (relative || forceCursorVisible || hardwareHovering || dragging
                || mouseInput.hasAnyButton() || hardwareButtonState != 0) {
            return;
        }
        if (cursorFadeAnimator != null) cursorFadeAnimator.cancel();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            cursorAlpha = 0f;
            cursor.invalidate();
            return;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(cursorAlpha, 0f);
        cursorFadeAnimator = anim;
        anim.setDuration(220L);
        anim.addUpdateListener(a -> {
            if (cursorFadeAnimator != a) return;
            cursorAlpha = (float) a.getAnimatedValue();
            cursor.invalidate();
        });
        anim.start();
    }

    private void onPointerActivity() {
        showCursorImmediately();
        if (!relative && !forceCursorVisible && !hardwareHovering) {
            scheduleDirectCursorHide(DIRECT_CURSOR_HIDE_DELAY_MS);
        }
    }

    private void pulseCursor() {
        onPointerActivity();
        clickPulseUntilMs = SystemClock.uptimeMillis() + CLICK_PULSE_MS;
        cursor.invalidate();
        cursor.postInvalidateDelayed(CLICK_PULSE_MS + 16L);
    }

    void setSessionGestureExclusion(boolean enabled) {
        sessionGestureExclusion = enabled;
        updateGestureExclusion();
    }

    void updateGestureExclusion() {
        updateGestureExclusion(getRootWindowInsets());
    }

    @Override public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        updateGestureExclusion(insets);
        return super.onApplyWindowInsets(insets);
    }

    private void updateGestureExclusion(WindowInsets insets) {
        if (Build.VERSION.SDK_INT < 29) return;
        // 放开全屏左右边缘系统手势排除区，避免全面屏侧滑返回手势被拦截成移动鼠标
        setSystemGestureExclusionRects(java.util.Collections.emptyList());
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateGestureExclusion();
        cancelPen();
        post(this::fit);
    }
    private float smoothedSpeedDpPerMs;
    private float palmSpeedDpPerMs;

    private boolean containsWithEdgeTolerance(float px, float py) {
        if (viewport.width() <= 0 || viewport.height() <= 0) return false;
        float tol = 16f * density;
        return px >= viewport.left() - tol && px <= viewport.left() + viewport.width() + tol
                && py >= viewport.top() - tol && py <= viewport.top() + viewport.height() + tol;
    }

    private void moveDirectScreenDelta(float dxPx, float dyPx, long dtMs) {
        if (pictureInPicture || viewport.width() <= 0 || viewport.height() <= 0) return;
        if (!Float.isFinite(dxPx) || !Float.isFinite(dyPx) || (dxPx == 0f && dyPx == 0f)) return;
        float safeDensity = density > 0f ? density : 1f;
        if (dtMs > 85L) palmSpeedDpPerMs = 0f;
        float distDp = (float) Math.hypot(dxPx, dyPx) / safeDensity;
        palmSpeedDpPerMs = PointerBallistics.smoothSpeedDpPerMs(palmSpeedDpPerMs, distDp, dtMs);
        float mult = PointerBallistics.palmDragMultiplier(
                palmSpeedDpPerMs, pointerSensitivity, pointerAcceleration);
        float scaledDx = dxPx * mult;
        float scaledDy = dyPx * mult;
        float nextX = Math.max(0f, Math.min(1f, x + scaledDx / viewport.width()));
        float nextY = Math.max(0f, Math.min(1f, y + scaledDy / viewport.height()));
        viewport.panForPointer(nextX, nextY, y, scaledDy, EDGE_FOLLOW_INSET_DP * density);
        applyViewport();
        mouseInput.move(nextX, nextY);
        notifyCursorPosition(false);
        onPointerActivity();
    }

    private void moveRelativeBallistic(float rawDx, float rawDy, long dtMs, boolean fromScreenTouch) {
        if (pictureInPicture || viewport.width() <= 0 || viewport.height() <= 0) return;
        if (!Float.isFinite(rawDx) || !Float.isFinite(rawDy) || (rawDx == 0f && rawDy == 0f)) return;
        float safeDensity = density > 0f ? density : 1f;
        if (dtMs > 85L) smoothedSpeedDpPerMs = 0f;
        float distDp = (float) Math.hypot(rawDx, rawDy) / safeDensity;
        smoothedSpeedDpPerMs = PointerBallistics.smoothSpeedDpPerMs(smoothedSpeedDpPerMs, distDp, dtMs);
        float mult = PointerBallistics.effectiveMultiplierForSpeed(
                smoothedSpeedDpPerMs, pointerSensitivity, pointerAcceleration);
        float dx = rawDx * mult;
        float dy = rawDy * mult;
        if (dx == 0f && dy == 0f) return;
        float nextX = Math.max(0f, Math.min(1f, x + dx / viewport.width()));
        float nextY = Math.max(0f, Math.min(1f, y + dy / viewport.height()));
        viewport.panForPointer(nextX, nextY, y, dy, EDGE_FOLLOW_INSET_DP * density);
        applyViewport();
        mouseInput.move(nextX, nextY);
        notifyCursorPosition(fromScreenTouch);
        onPointerActivity();
    }

    private boolean isHardwareMouse(MotionEvent event) {
        if (event.getPointerCount() > 0 && event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) {
            return true;
        }
        return (event.getSource() & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE;
    }

    private boolean usesRelativeMotion(MotionEvent event) {
        return relative && !isHardwareMouse(event);
    }
    private boolean updateAbsoluteCursor(float px, float py, boolean allowEdgePan, boolean fromScreenTouch) {
        if (isViewOnly() || viewport.width() <= 0 || viewport.height() <= 0) return false;
        if (allowEdgePan && (px != lastX || py != lastY)
                && viewport.panForAbsolutePointer(px, py, EDGE_FOLLOW_INSET_DP * density)) {
            applyViewport();
        }
        x = viewport.normalizedX(px);
        y = viewport.normalizedY(py);
        lastX = px;
        lastY = py;
        mouseInput.move(x, y);
        notifyCursorPosition(fromScreenTouch);
        onPointerActivity();
        return true;
    }

    private boolean handleHover(MotionEvent event) {
        if (isViewOnly()) return true;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_HOVER_EXIT) {
            hardwareHovering = false;
            if (!relative && !forceCursorVisible) scheduleDirectCursorHide(DIRECT_CURSOR_HIDE_DELAY_MS);
            return true;
        }
        if (action == MotionEvent.ACTION_HOVER_ENTER || action == MotionEvent.ACTION_HOVER_MOVE) {
            hardwareHovering = true;
            showCursorImmediately();
            float px = event.getX(), py = event.getY();
            if (viewport.contains(px, py)) {
                updateAbsoluteCursor(px, py, action == MotionEvent.ACTION_HOVER_MOVE, false);
            }
        }
        return true;
    }

    boolean forwardRawTouchpadScroll(MotionEvent event) {
        if (isViewOnly() || pictureInPicture || !hasWindowFocus()) return false;
        if (event.getActionMasked() != MotionEvent.ACTION_SCROLL
                || !event.isFromSource(InputDevice.SOURCE_TOUCHPAD)
                || event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) {
            return false;
        }
        return handleGenericMotion(event);
    }

    private boolean handleGenericMotion(MotionEvent event) {
        if (isViewOnly()) return true;
        int action = event.getActionMasked();
        float px = event.getX(), py = event.getY();
        if (action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_HOVER_ENTER) {
            return handleHover(event);
        }
        if (viewport.contains(px, py) && isHardwareMouse(event)) {
            updateAbsoluteCursor(px, py, true, false);
        }
        if (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) {
            if (viewport.contains(px, py) || hardwareButtonState != 0) {
                syncHardwareMouseButtons(event.getButtonState());
            }
            return true;
        }
        if (action == MotionEvent.ACTION_SCROLL) {
            float vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (vScroll != 0f) {
                if (Math.abs(vScroll) >= 0.95f) {
                    hardwareWheelAccumulator.reset();
                    int count = Math.min(12, Math.max(1, Math.round(Math.abs(vScroll))));
                    int dir = vScroll > 0f ? 1 : -1;
                    for (int i = 0; i < count; i++) mouseInput.wheelAt(x, y, 0, dir, session.wheelBackend());
                } else {
                    int ticks = hardwareWheelAccumulator.consume(vScroll, 0.35f, true);
                    emitScrollTicks(ticks, false);
                }
                onPointerActivity();
            }
        }
        return true;
    }

    private static boolean isPen(MotionEvent event, int index) {
        int tool = event.getToolType(index);
        return tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER;
    }

    private void cancelPen() {
        if (penPointer < 0) return;
        if (nativePenStroke) session.touch(new float[0]);
        else mouseInput.gestureLeft(false);
        penPointer = -1;
        penDevice = NO_MOUSE;
    }

    void setNativeTouch(boolean value) {
        if (nativeTouch == value) return;
        releaseMouse();
        nativeTouch = value;
    }

    void setGameMode(boolean active) {
        releaseMouse();
        gameMode = active;
        refreshCursorVisibility();
    }

    void cancelContacts() {
        if (contacts.isEmpty()) return;
        contacts.clear();
        session.touch(new float[0]);
    }

    boolean acceptsGameTaps() {
        return gameMode && !nativeTouch && !pictureInPicture && !viewOnly && !session.isViewOnly() && session.supportsNativeTouch();
    }

    void sendGameTap(float px, float py) {
        if (!acceptsGameTaps() || !viewport.contains(px, py)) return;
        float nx = viewport.normalizedX(px), ny = viewport.normalizedY(py);
        viewport.recordPrimaryInput(ny);
        if (remoteFocusChanged != null) remoteFocusChanged.run();
        session.touch(new float[]{0, 0, nx, ny});
        session.touch(new float[]{0, 2, nx, ny});
    }

    boolean handleNativeTouch(MotionEvent event) {
        if (!nativeTouch || pictureInPicture || viewOnly || session.isViewOnly() || !session.supportsNativeTouch()) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) { cancelContacts(); return true; }
        if (contacts.isEmpty() && action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_POINTER_DOWN) return true;
        float[] frame = new float[4 * Math.min(event.getPointerCount(), 10)];
        int size = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (event.getToolType(i) != MotionEvent.TOOL_TYPE_FINGER) continue;
            int id = event.getPointerId(i);
            float px = event.getX(i), py = event.getY(i);
            int phase = 1;
            if (action != MotionEvent.ACTION_MOVE) {
                if (i != event.getActionIndex()) continue;
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                    if (!viewport.contains(px, py) || contacts.size() >= 10 || !contacts.add(id)) continue;
                    if (contacts.size() == 1) {
                        viewport.recordPrimaryInput(viewport.normalizedY(py));
                        if (remoteFocusChanged != null) remoteFocusChanged.run();
                    }
                    phase = 0;
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
                    phase = 2;
                } else continue;
            }
            if (!contacts.contains(id)) continue;
            frame[size++] = id;
            frame[size++] = phase;
            frame[size++] = viewport.normalizedX(px);
            frame[size++] = viewport.normalizedY(py);
            if (phase == 2) contacts.remove(id);
        }
        if (size > 0) {
            session.touch(size == frame.length ? frame : java.util.Arrays.copyOf(frame, size));
        }
        return true;
    }

    private void penSample(MotionEvent event, int index, int history, int phase) {
        boolean current = history < 0;
        float px = viewport.normalizedX(current ? event.getX(index) : event.getHistoricalX(index, history));
        float py = viewport.normalizedY(current ? event.getY(index) : event.getHistoricalY(index, history));
        if (!nativePenStroke) {
            mouseInput.move(px, py);
            if (phase != 1) mouseInput.gestureLeft(phase == 0);
            return;
        }
        float pressure = current ? event.getPressure(index) : event.getHistoricalPressure(index, history);
        double tilt = current ? event.getAxisValue(MotionEvent.AXIS_TILT, index) :
                event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, index, history);
        double orientation = current ? event.getOrientation(index) : event.getHistoricalOrientation(index, history);
        double height = Math.cos(tilt), radius = Math.sin(tilt);
        int tiltX = (int) Math.round(Math.toDegrees(Math.atan2(radius * Math.sin(orientation), height)));
        int tiltY = (int) Math.round(Math.toDegrees(Math.atan2(-radius * Math.cos(orientation), height)));
        int flags = (event.getButtonState() & MotionEvent.BUTTON_STYLUS_PRIMARY) != 0 ? 1 : 0;
        if (event.getToolType(index) == MotionEvent.TOOL_TYPE_ERASER) flags |= 2;
        session.pen(new float[]{0, phase, px, py, phase == 2 ? 0 : Math.max(0, Math.min(1, pressure)),
                Math.max(-90, Math.min(90, tiltX)), Math.max(-90, Math.min(90, tiltY)), flags});
    }

    private boolean handlePen(MotionEvent event) {
        int action = event.getActionMasked();
        int changed = event.getActionIndex();
        if (penPointer < 0) {
            if (!isPen(event, changed) || !session.supportsNativePen()) return false;
            if ((action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_POINTER_DOWN) ||
                    isViewOnly() || pictureInPicture ||
                    !viewport.contains(event.getX(changed), event.getY(changed))) return true;
            releaseMouse();
            penPointer = event.getPointerId(changed);
            penDevice = event.getDeviceId();
            nativePenStroke = true;
            viewport.recordPrimaryInput(viewport.normalizedY(event.getY(changed)));
            if (remoteFocusChanged != null) remoteFocusChanged.run();
            penSample(event, changed, -1, 0);
            return true;
        }
        if (event.getDeviceId() != penDevice) return true;
        int index = event.findPointerIndex(penPointer);
        if (action == MotionEvent.ACTION_CANCEL || (nativePenStroke && !session.supportsNativePen())) {
            cancelPen();
        } else if (index >= 0 && action == MotionEvent.ACTION_MOVE) {
            for (int h = 0; h < event.getHistorySize(); h++) penSample(event, index, h, 1);
            penSample(event, index, -1, 1);
        } else if (index == changed && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)) {
            if (Build.VERSION.SDK_INT >= 33 && (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0) cancelPen();
            else {
                penSample(event, index, -1, 2);
                penPointer = -1;
                penDevice = NO_MOUSE;
            }
        }
        return true;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (penPointer >= 0 || (session.supportsNativePen() && isPen(event, event.getActionIndex()))) {
            if (!onFilterTouchEventForSecurity(event)) return false;
            if (handlePen(event)) return true;
        }
        return super.dispatchTouchEvent(event);
    }

    private boolean handleHardwareMouseTouch(MotionEvent event) {
        int action = event.getActionMasked();
        if (viewOnly) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                syncHardwareMouseButtons(0);
            }
            return true;
        }
        float px = event.getX(), py = event.getY();
        if (action == MotionEvent.ACTION_DOWN && !viewport.contains(px, py)) {
            return false;
        }
        if (viewport.contains(px, py) || hardwareButtonState != 0) {
            updateAbsoluteCursor(px, py, action == MotionEvent.ACTION_MOVE, false);
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (hardwareButtonState == 0 && action == MotionEvent.ACTION_UP && viewport.contains(px, py)) {
                // Tap-to-click on external keyboard trackpad that emits DOWN/UP with buttonState == 0
                pulseCursor();
                click(1, 2);
            } else {
                syncHardwareMouseButtons(0);
            }
        } else {
            int state = event.getButtonState();
            if (action == MotionEvent.ACTION_DOWN && state == 0) {
                // External trackpad physical press or tap without button bitmask
                state = MotionEvent.BUTTON_PRIMARY;
            }
            syncHardwareMouseButtons(state);
        }
        return true;
    }

    private void syncHardwareMouseButtons(int nextState) {
        int masked = nextState & (MotionEvent.BUTTON_PRIMARY
                | MotionEvent.BUTTON_SECONDARY | MotionEvent.BUTTON_TERTIARY);
        int diff = hardwareButtonState ^ masked;
        if (diff == 0) return;
        hardwareButtonState = masked;
        if ((diff & MotionEvent.BUTTON_PRIMARY) != 0) {
            sendMouse(x, y, (masked & MotionEvent.BUTTON_PRIMARY) != 0 ? 1 : 2, 0, false);
        }
        if ((diff & MotionEvent.BUTTON_SECONDARY) != 0) {
            sendMouse(x, y, (masked & MotionEvent.BUTTON_SECONDARY) != 0 ? 3 : 4, 0, false);
        }
        if ((diff & MotionEvent.BUTTON_TERTIARY) != 0) {
            sendMouse(x, y, (masked & MotionEvent.BUTTON_TERTIARY) != 0 ? 5 : 6, 0, false);
        }
        onPointerActivity();
        cursor.invalidate();
    }

    private void click(int down, int up) {
        mouseInput.click(down, up);
    }

    private void fireRightClickWithFeedback() {
        int haptic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? HapticFeedbackConstants.CONTEXT_CLICK
                : HapticFeedbackConstants.LONG_PRESS;
        performHapticFeedback(haptic);
        pulseCursor();
        click(3, 4);
    }

    private void emitScrollTicks(int signedTicks, boolean haptic) {
        if (signedTicks == 0 || viewOnly) return;
        int dir = signedTicks > 0 ? 1 : -1;
        int count = Math.abs(signedTicks);
        for (int i = 0; i < count; i++) {
            session.pointer(x, y, 7, dir);
        }
        if (haptic) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        onPointerActivity();
    }

    private boolean touch(MotionEvent e) {
        if (isHardwareMouse(e)) {
            return handleHardwareMouseTouch(e);
        }

        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelTimers();
            scrollAccumulator.reset();
            twoFinger = pinching = viewportPanActive = twoFingerScrolling = false;
            twoFingerTapCandidate = false;
            longPressTriggered = false;
            tapDragCandidate = false;
            maxPointersInGesture = 1;

            touchRevision = mouseInput.revision();
            suppressPointerGesture = mouseInput.hasVirtualButton();
            downX = lastX = e.getX();
            downY = lastY = e.getY();
            downTimeMs = lastMoveTimeMs = e.getEventTime();
            smoothedSpeedDpPerMs = 0f;
            palmSpeedDpPerMs = 0f;
            relativeMoveUnlocked = false;
            directTouchValid = containsWithEdgeTolerance(downX, downY);
            onPointerActivity();

            if (!viewOnly) {
                boolean stylusSecondary = e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS
                        && (e.getButtonState() & (MotionEvent.BUTTON_STYLUS_PRIMARY | MotionEvent.BUTTON_SECONDARY)) != 0;
                if (stylusSecondary) {
                    if (!usesRelativeMotion(e) && directTouchValid) {
                        updateAbsoluteCursor(downX, downY, false, true);
                    }
                    if (usesRelativeMotion(e) || directTouchValid) {
                        longPressTriggered = true;
                        fireRightClickWithFeedback();
                    }
                    return true;
                }

                if (suppressPointerGesture) {
                    // Two-hand multi-touch synergy: virtual button is already held on VirtualMouseBar / KeymapOverlay.
                    if (!usesRelativeMotion(e) && directTouchValid) {
                        updateAbsoluteCursor(downX, downY, false, true);
                    }
                } else if (usesRelativeMotion(e)) {
                    // Trackpad mode: NEVER move on ACTION_DOWN so thumb taps stay pixel-accurate.
                    // Engage tap-and-drag only if the second touch slides past tapDragSlopPx, so double-taps stay crisp.
                    if (lastSingleTapUpTimeMs > 0L
                            && (downTimeMs - lastSingleTapUpTimeMs) <= DOUBLE_TAP_WINDOW_MS
                            && Math.hypot(downX - lastSingleTapX, downY - lastSingleTapY) <= doubleTapSlopPx) {
                        tapDragCandidate = true;
                    } else {
                        handler.postDelayed(longPressRunnable, LONG_PRESS_TIMEOUT_MS);
                    }
                } else if (directTouchValid) {
                    handler.postDelayed(longPressRunnable, LONG_PRESS_TIMEOUT_MS);
                }
            }
            return true;
        }

        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            cancelTimers();
            tapDragCandidate = false;
            lastSingleTapUpTimeMs = 0L;
            if (dragging) {
                mouseInput.gestureLeft(false);
                dragging = false;
            }
            maxPointersInGesture = Math.max(maxPointersInGesture, e.getPointerCount());
            if (!twoFinger) {
                twoFinger = true;
                twoFingerDownTimeMs = e.getEventTime();
                scrollAccumulator.reset();
                if (e.getPointerCount() == 2 && !viewOnly && !suppressPointerGesture()
                        && (e.getEventTime() - downTimeMs) <= 180L) {
                    twoFingerTapCandidate = true;
                    p0StartX = e.getX(0);
                    p0StartY = e.getY(0);
                    p1StartX = e.getX(1);
                    p1StartY = e.getY(1);
                    twoFingerStartMidX = (p0StartX + p1StartX) * 0.5f;
                    twoFingerStartMidY = (p0StartY + p1StartY) * 0.5f;
                }
            } else {
                twoFingerTapCandidate = false;
            }
            if (e.getPointerCount() > 2) twoFingerTapCandidate = false;
            updateTwoFingers(e);
            return true;
        }

        if (twoFinger && e.getPointerCount() >= 2 && (action == MotionEvent.ACTION_MOVE
                || action == MotionEvent.ACTION_POINTER_UP)) {
            if (action == MotionEvent.ACTION_MOVE && twoFingerTapCandidate) {
                if (e.getPointerCount() != 2
                        || Math.hypot(e.getX(0) - p0StartX, e.getY(0) - p0StartY) > twoFingerTapSlopPx
                        || Math.hypot(e.getX(1) - p1StartX, e.getY(1) - p1StartY) > twoFingerTapSlopPx) {
                    twoFingerTapCandidate = false;
                }
            }
            updateTwoFingers(e);
            return true;
        }

        if (!twoFinger && action == MotionEvent.ACTION_MOVE) {
            if (touchRevision != mouseInput.revision()) {
                // Virtual mouse button was pressed mid-gesture by the other thumb
                cancelTimers();
                tapDragCandidate = false;
                dragging = false;
            }
            float px = e.getX(), py = e.getY();
            long nowMs = e.getEventTime();
            float distFromDown = (float) Math.hypot(px - downX, py - downY);

            if (viewOnly) {
                if (viewport.isZoomed()) {
                    viewport.panBy(px - lastX, py - lastY);
                    applyViewport();
                    lastX = px;
                    lastY = py;
                }
                return true;
            }

            if (usesRelativeMotion(e)) {
                if (tapDragCandidate && !dragging && !suppressPointerGesture() && distFromDown >= tapDragSlopPx) {
                    mouseInput.gestureLeft(true);
                    dragging = true;
                    pulseCursor();
                }

                boolean immediateMode = dragging || suppressPointerGesture();
                float deadzonePx = (immediateMode || (nowMs - downTimeMs) > PointerBallistics.TAP_STABILIZE_MS)
                        ? PointerBallistics.SLOW_NUDGE_DEADZONE_DP * density
                        : PointerBallistics.TAP_DEADZONE_DP * density;

                if (!relativeMoveUnlocked) {
                    if (distFromDown < deadzonePx) {
                        return true;
                    }
                    cancelTimers();
                    relativeMoveUnlocked = true;
                    float excessRatio = Math.max(0f, (distFromDown - deadzonePx) / Math.max(0.001f, distFromDown));
                    float stepDx = (px - downX) * excessRatio;
                    float stepDy = (py - downY) * excessRatio;
                    moveRelativeBallistic(stepDx, stepDy, (long) PointerBallistics.FALLBACK_DT_MS, true);
                    lastX = px;
                    lastY = py;
                    lastMoveTimeMs = nowMs;
                } else {
                    // Fold batched high-refresh-rate historical samples into the velocity EMA
                    // so 120/144Hz starts, stops, and diagonal curves stay butter-smooth.
                    float prevX = lastX;
                    float prevY = lastY;
                    long prevT = lastMoveTimeMs;
                    int historySize = e.getHistorySize();
                    float safeDensity = density > 0f ? density : 1f;
                    for (int h = 0; h < historySize; h++) {
                        float hx = e.getHistoricalX(0, h);
                        float hy = e.getHistoricalY(0, h);
                        long ht = e.getHistoricalEventTime(h);
                        float hDistDp = (float) Math.hypot(hx - prevX, hy - prevY) / safeDensity;
                        long hDt = ht - prevT;
                        if (hDistDp > 0f && hDt > 0L) {
                            smoothedSpeedDpPerMs = PointerBallistics.smoothSpeedDpPerMs(
                                    smoothedSpeedDpPerMs, hDistDp, hDt);
                        }
                        prevX = hx;
                        prevY = hy;
                        prevT = ht;
                    }
                    float stepDx = px - lastX;
                    float stepDy = py - lastY;
                    if (stepDx != 0f || stepDy != 0f) {
                        moveRelativeBallistic(stepDx, stepDy, Math.max(1L, nowMs - prevT), true);
                        lastX = px;
                        lastY = py;
                        lastMoveTimeMs = nowMs;
                    }
                    updateSurfaceEdgeGlide(px, py);
                }
            } else {
                // Direct touch mode (屏幕触控)
                if (suppressPointerGesture()) {
                    if (directTouchValid || containsWithEdgeTolerance(px, py)) {
                        directTouchValid = true;
                        updateAbsoluteCursor(px, py, true, true);
                        lastMoveTimeMs = nowMs;
                    }
                } else if (!longPressTriggered) {
                    if (!dragging && distFromDown >= touchSlopPx) {
                        cancelTimers();
                        if (directTouchValid) {
                            updateAbsoluteCursor(downX, downY, false, true);
                            mouseInput.gestureLeft(true);
                            dragging = true;
                            pulseCursor();
                        }
                    }
                    if (dragging) {
                        updateAbsoluteCursor(px, py, true, true);
                        lastMoveTimeMs = nowMs;
                    }
                }
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            cancelTimers();
            boolean canceled = action == MotionEvent.ACTION_CANCEL;
            if (dragging) {
                mouseInput.gestureLeft(false);
                dragging = false;
                lastSingleTapUpTimeMs = 0L;
            } else if (!canceled && !viewOnly && !suppressPointerGesture() && !longPressTriggered) {
                if (twoFinger) {
                    if (twoFingerTapCandidate && maxPointersInGesture == 2 && !pinching && !twoFingerScrolling
                            && (e.getEventTime() - downTimeMs) <= TWO_FINGER_TAP_MAX_TOTAL_MS
                            && (e.getEventTime() - twoFingerDownTimeMs) <= TWO_FINGER_TAP_MAX_PAIR_MS) {
                        if (usesRelativeMotion(e)) {
                            fireRightClickWithFeedback();
                        } else if (containsWithEdgeTolerance(twoFingerStartMidX, twoFingerStartMidY)) {
                            updateAbsoluteCursor(twoFingerStartMidX, twoFingerStartMidY, false, true);
                            fireRightClickWithFeedback();
                        }
                    }
                    lastSingleTapUpTimeMs = 0L;
                } else {
                    float totalMove = (float) Math.hypot(e.getX() - downX, e.getY() - downY);
                    if (usesRelativeMotion(e)) {
                        if (!relativeMoveUnlocked && totalMove <= touchSlopPx) {
                            pulseCursor();
                            cursor.performClick();
                            if (tapDragCandidate) {
                                // Second tap of a double-click completed; reset so a subsequent move doesn't drag!
                                lastSingleTapUpTimeMs = 0L;
                            } else {
                                lastSingleTapUpTimeMs = e.getEventTime();
                                lastSingleTapX = e.getX();
                                lastSingleTapY = e.getY();
                            }
                        } else {
                            lastSingleTapUpTimeMs = 0L;
                        }
                    } else if (directTouchValid && totalMove <= touchSlopPx && containsWithEdgeTolerance(e.getX(), e.getY())) {
                        updateAbsoluteCursor(e.getX(), e.getY(), false, true);
                        pulseCursor();
                        cursor.performClick();
                        lastSingleTapUpTimeMs = 0L;
                    }
                }
            }
            tapDragCandidate = false;
            twoFingerTapCandidate = false;
            twoFingerScrolling = false;
            scrollAccumulator.reset();
            viewport.finishGesture();
            applyViewport();
            viewportPanActive = false;
            onPointerActivity();
        }
        return true;
    }

    private void updateTwoFingers(MotionEvent event) {
        int action = event.getActionMasked();
        int lifted = action == MotionEvent.ACTION_POINTER_UP ? event.getActionIndex() : -1;
        int count = event.getPointerCount() - (lifted >= 0 ? 1 : 0);
        if (count <= 0) return;
        float focusX = 0, focusY = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (i == lifted) continue;
            focusX += event.getX(i);
            focusY += event.getY(i);
        }
        focusX /= count;
        focusY /= count;
        float radiusSum = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (i == lifted) continue;
            radiusSum += (float) Math.hypot(event.getX(i) - focusX, event.getY(i) - focusY);
        }
        float span = Math.max(pinchSlop, 2 * radiusSum / count);
        boolean canMoveViewport = !mouseInput.hasVirtualButton() && viewport.width() > 0;
        if (action == MotionEvent.ACTION_MOVE && count >= 2 && canMoveViewport) {
            moveTwoFingers(focusX, focusY, span);
        } else {
            // A change of contacts establishes a new baseline without moving the image.
            pinchSpan = span;
            pinching = pinching && count >= 2 && canMoveViewport;
            viewportPanActive = viewport.isZoomed() && viewport.contains(focusX, focusY);
            scrollAccumulator.reset();
        }
        twoFingerX = focusX;
        twoFingerY = focusY;
    }

    private void moveTwoFingers(float focusX, float focusY, float span) {
        float pinchThreshold = twoFingerScrolling ? pinchSlop * 2.5f : pinchSlop * 1.65f;
        if (!pinching && Math.abs(span - pinchSpan) >= pinchThreshold) {
            pinching = true;
            twoFingerTapCandidate = false;
            scrollAccumulator.reset();
        }
        if (pinching) {
            viewport.zoomBy(span / pinchSpan, twoFingerX, twoFingerY);
            pinchSpan = span;
        }
        if (pinching || viewport.isZoomed()) {
            // Pinches can start in the letterbox. A pan alone starts over the image.
            if (pinching || viewportPanActive || viewport.contains(focusX, focusY)) {
                viewportPanActive = true;
                twoFingerTapCandidate = false;
                viewport.panBy(focusX - twoFingerX, focusY - twoFingerY);
                applyViewport();
            }
        } else if (!isViewOnly() && (relative || viewport.contains(focusX, focusY))) {
            float dy = focusY - twoFingerY;
            float stepPx = PointerBallistics.SCROLL_STEP_DP * density;
            int ticks = scrollAccumulator.consume(dy, stepPx, naturalScroll);
            if (ticks != 0) {
                twoFingerScrolling = true;
                twoFingerTapCandidate = false;
                emitScrollTicks(ticks, false);
            }
        }
    }

    @Override public boolean performClick() { super.performClick(); return true; }
    @Override public void surfaceCreated(SurfaceHolder holder) {
        activeSurface = holder.getSurface();
        applySurfaceFrameRate();
        session.surface(activeSurface);
    }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        activeSurface = holder.getSurface();
        applySurfaceFrameRate();
    }
    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        activeSurface = null;
        releaseMouse();
        session.surface(null);
    }
    @Override protected void onDetachedFromWindow() {
        handler.removeCallbacks(autoHideCursorRunnable);
        if (cursorFadeAnimator != null) {
            cursorFadeAnimator.cancel();
            cursorFadeAnimator = null;
        }
        releaseMouse();
        super.onDetachedFromWindow();
    }

    private final class Cursor extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();
        private final float cursorScale;

        Cursor(Context context) {
            super(context);
            setClickable(true);
            setDefaultFocusHighlightEnabled(false);
            setContentDescription(L10n.tr("远程桌面触控区域"));
            android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
            float shortSideDp = Math.min(dm.widthPixels, dm.heightPixels) / Math.max(1f, dm.density);
            cursorScale = shortSideDp < 540f ? 0.64f : 0.76f;
            // High-craft Windows 11 / macOS sculpted desktop pointer arrow
            // Hotspot tip is anchored cleanly at (0, 0).
            arrow.moveTo(0f, 0f);
            arrow.lineTo(0f, 19.2f);
            arrow.lineTo(4.7f, 14.9f);
            arrow.lineTo(8.1f, 22.4f);
            arrow.quadTo(8.7f, 23.5f, 9.9f, 22.9f);
            arrow.lineTo(11.3f, 22.2f);
            arrow.quadTo(12.4f, 21.6f, 11.8f, 20.4f);
            arrow.lineTo(8.4f, 13.1f);
            arrow.lineTo(14.6f, 12.7f);
            arrow.close();
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent event) { return touch(event); }

        @Override public boolean performClick() {
            super.performClick();
            if (!viewOnly) click(1, 2);
            return true;
        }

        @Override protected void onDraw(Canvas canvas) {
            if (isViewOnly() || viewport.width() <= 0 || viewport.height() <= 0) return;
            float alpha = (relative || forceCursorVisible || hardwareHovering) ? 1f : cursorAlpha;
            if (alpha <= 0.01f) return;

            boolean buttonActive = dragging || mouseInput.hasAnyButton()
                    || hardwareButtonState != 0
                    || SystemClock.uptimeMillis() < clickPulseUntilMs;

            int alphaInt = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
            float tipX = viewport.left() + x * viewport.width();
            float tipY = viewport.top() + y * viewport.height();
            boolean nearHiddenEdge = tipX > getWidth() - 8f * density || tipY > getHeight() - 8f * density;
            int saved = canvas.save();
            canvas.translate(tipX, tipY);
            canvas.scale(density * cursorScale, density * cursorScale);

            if (buttonActive) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.argb(Math.round(alpha * 54f), 0x3B, 0x82, 0xF6));
                canvas.drawCircle(0f, 0f, 9.5f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.5f);
                paint.setColor(Color.argb(Math.round(alpha * 195f), 0x60, 0xA5, 0xFA));
                canvas.drawCircle(0f, 0f, 9.5f, paint);
            } else if (nearHiddenEdge) {
                // Keep the cursor hotspot unmistakable even when the arrow body extends past the right/bottom edge.
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.6f);
                paint.setColor(Color.argb(Math.round(alpha * 170f), 0x14, 0x16, 0x1B));
                canvas.drawCircle(0f, 0f, 6.2f, paint);
                paint.setStrokeWidth(1.1f);
                paint.setColor(Color.argb(Math.round(alpha * 220f), 0xFF, 0xFF, 0xFF));
                canvas.drawCircle(0f, 0f, 6.2f, paint);
            } else if (!relative && !forceCursorVisible) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.2f);
                paint.setColor(Color.argb(Math.round(alpha * 110f), 0xFF, 0xFF, 0xFF));
                canvas.drawCircle(0f, 0f, 7.5f, paint);
            }

            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);

            // Soft drop shadow so the white pointer reads clearly over bright white documents
            int shadowSave = canvas.save();
            canvas.translate(0.75f, 1.25f);
            paint.setStyle(Paint.Style.FILL_AND_STROKE);
            paint.setStrokeWidth(1.8f);
            paint.setColor(Color.argb(Math.round(alpha * 92f), 0, 0, 0));
            canvas.drawPath(arrow, paint);
            canvas.restoreToCount(shadowSave);

            // Crisp dark charcoal outline + bright white body
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.75f);
            paint.setColor(Color.argb(alphaInt, 0x14, 0x16, 0x1B));
            canvas.drawPath(arrow, paint);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(buttonActive
                    ? Color.argb(alphaInt, 0xEA, 0xF2, 0xFF)
                    : Color.argb(alphaInt, 0xFF, 0xFF, 0xFF));
            canvas.drawPath(arrow, paint);
            canvas.restoreToCount(saved);
        }
    }
}
