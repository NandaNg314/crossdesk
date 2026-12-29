package cn.crossdesk.mobile;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.PointerIcon;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

@SuppressLint("ViewConstructor") // Constructed only with a live session, never from XML.
final class RemoteVideoView extends FrameLayout implements SurfaceHolder.Callback {
    interface CursorPositionListener {
        void onCursorPositionChanged(float screenX, float screenY, boolean fromScreenTouch);
    }

    interface DesktopMouseControls {
        boolean allowsMouseCapture();
        void desktopCaptureChanged(boolean captured);
        boolean handleCapturedMouse(float px, float py, MotionEvent event);
    }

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

    private static final long MIN_CLICK_MS = 32L;
    private static final long CURSOR_ECHO_MS = 300L;
    private static final long DIRECT_CURSOR_HIDE_DELAY_MS = 1200L;
    private static final long CLICK_PULSE_MS = 150L;
    private static final long PEN_TAP_MS = 180L;
    private static final float EDGE_FOLLOW_INSET_DP = 36f;
    private static final float SURFACE_EDGE_GLIDE_ZONE_DP = 22f;
    private static final float SURFACE_EDGE_GLIDE_MIN_TRAVEL_DP = 10f;
    private static final float SURFACE_EDGE_GLIDE_DP_PER_MS = 0.62f;
    private static final int NO_MOUSE = Integer.MIN_VALUE;

    private final SurfaceView video;
    private final Cursor cursor;
    private final Session session;
    final RemoteMouseInput mouseInput;
    java.util.function.IntConsumer videoBottomChanged;
    Runnable remoteFocusChanged;
    CursorPositionListener cursorPositionListener;
    DesktopMouseControls desktopControls;

    private VirtualMouseBar virtualMouse;
    private VirtualMousePreference.Mode mouseBarMode = VirtualMousePreference.Mode.MANUAL;
    private boolean invertWheel;
    private float fixedTipX, fixedTipY;
    private boolean landscapeAtFit;
    private boolean nativeTouchMovedPointer;
    private float virtualX = Float.NaN, virtualY, barMinX, barMinY, barMaxX, barMaxY;
    private float manualBarX = Float.NaN, manualBarY = Float.NaN;

    private Surface activeSurface;
    private int streamFrameRate;
    private final Handler gestureHandler = new Handler(Looper.getMainLooper());
    private final Handler handler = gestureHandler;
    private long leftDownTime;
    private Runnable pendingClickRelease;
    private final Runnable holdFinger = this::beginHeldDrag;
    private MotionEvent fingerDown;
    private boolean fingerMoved, injectedMouseStroke, mouseStrokeActive, multiFinger;
    private final int dragSlop;
    private final float fingerTapRadius, penTapRadius;
    private float fingerDownX, fingerDownY;
    private long lastTapTime = -1;
    private float lastTapX, lastTapY;
    private final TwoFingerTap twoFingerTap;
    private final TwoFingerGesture twoFingerGesture;
    private final TwoFingerScroll scroll;
    private final TwoFingerGesture trackpadGesture;
    private final TwoFingerScroll trackpadScroll;
    private float rightClickX, rightClickY, gestureX, gestureY;

    private final RemoteViewport viewport = new RemoteViewport();
    private final RemoteViewport pictureInPictureViewport = new RemoteViewport();
    private final PointerBallistics.ScrollAccumulator scrollAccumulator = new PointerBallistics.ScrollAccumulator();
    private final PointerBallistics.ScrollAccumulator hardwareWheelAccumulator = new PointerBallistics.ScrollAccumulator();

    private boolean pictureInPicture;
    private boolean immersiveSession;
    private boolean sessionGestureExclusion = true;
    private int frameWidth = 16, frameHeight = 9, frameDisplay = -1;
    private float x = .5f, y = .5f;
    private boolean relative = true, viewportPanActive, viewOnly, forceCursorVisible;
    private boolean hardwareHovering;

    private int hardwarePointerDevice = NO_MOUSE;
    private int hardwareDragDevice = NO_MOUSE;
    private boolean physicalMouse;
    private boolean hardwarePointerPositioned;
    private float wheelX, wheelY;
    private int buttonsMissingFromState;
    private enum TrackpadPress {
        NONE, PENDING, DRAGGING, FINGER_PENDING, FINGER_SCROLL, CONTACTS, SYSTEM_SWIPE, WHEEL_ONLY;

        boolean isPending() { return this == PENDING || this == FINGER_PENDING; }
    }
    private TrackpadPress trackpadPress = TrackpadPress.NONE;
    private float trackpadDownX, trackpadDownY;
    private long trackpadScrollEndTime = -1;
    private MotionEvent pendingTrackpadMove;
    private final Runnable startTrackpadDrag = this::flushTrackpadMove;
    private float trackpadFocusX, trackpadFocusY;
    private final boolean huaweiHonorInput;
    private final SynthesizedMouseWheel synthesizedWheel;
    private boolean synthesizedWheelInside;
    private boolean gameMode, nativeTouch;
    private boolean autoCaptureDesktopMouse;
    private boolean captureOnMove = true, mouseCaptureRequested, desktopCaptureHintShown;
    private float gameDeltaX, gameDeltaY;

    private final Runnable checkMouseCapture = () -> {
        if (mouseCaptureRequested && !hasPointerCapture()) {
            // Keep ordinary absolute input working without retrying on every hover.
            captureOnMove = false;
            if (!gameMode) {
                mouseCaptureRequested = false;
                return;
            }
            releaseMouse();
            Toast.makeText(getContext(), L10n.tr("无法捕获游戏鼠标"), Toast.LENGTH_SHORT).show();
        }
    };

    private int penPointer = -1, penDevice = NO_MOUSE;
    private boolean nativePenStroke;
    private final List<float[]> pendingPen = new ArrayList<>();
    private final Runnable holdPen = this::startNativePen;
    private long penTapDeadline;
    private float penDownX, penDownY;
    private final java.util.Set<Integer> contacts = new java.util.HashSet<>();

    private float cursorAlpha = 1f;
    private long clickPulseUntilMs;
    private ValueAnimator cursorFadeAnimator;
    private final Paint cursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private boolean surfaceEdgeGlideActive;
    private float surfaceEdgeGlideVx, surfaceEdgeGlideVy;
    private long surfaceEdgeGlideLastMs;
    private float smoothedSpeedDpPerMs, palmSpeedDpPerMs;
    private float pointerSensitivity = PointerBallistics.DEFAULT_SENSITIVITY;
    private boolean pointerAcceleration = PointerBallistics.DEFAULT_ACCELERATION;

    private final Runnable surfaceEdgeGlideTick = new Runnable() {
        @Override public void run() {
            if (!surfaceEdgeGlideActive || viewOnly || pictureInPicture || multiFinger || !isAttachedToWindow()) {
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
                moveDirectBallistic(dx, dy, dt, true);
            }
            postOnAnimation(this);
        }
    };

    private final float density;
    private final float scrollStepPx;
    private final Runnable autoHideCursorRunnable = this::fadeOutDirectCursor;

    void setCursor(int shape, RemoteCursorBitmap bitmap) { cursor.setAppearance(shape, bitmap); }

    void setStreamFrameRate(int fps) {
        int clamped = Math.max(0, Math.min(240, fps));
        if (streamFrameRate == clamped) return;
        streamFrameRate = clamped;
        applySurfaceFrameRate(activeSurface);
    }

    private void applySurfaceFrameRate(Surface surface) {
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

    void positionMouseBar(VirtualMouseBar bar, float maxX, float maxY) {
        if (bar == null && virtualMouse == null) return;
        boolean visibilityChanged = bar != virtualMouse;
        maxX = Math.max(0f, maxX);
        maxY = Math.max(0f, maxY);
        if (visibilityChanged || barMinX != 0f || barMinY != 0f || maxX != barMaxX || maxY != barMaxY)
            twoFingerTap.cancel();
        barMinX = 0f;
        barMinY = 0f;
        virtualMouse = bar;
        if (visibilityChanged) refreshCursorVisibility();
        if (bar != null) bar.setPinned(mouseBarMode == VirtualMousePreference.Mode.PINNED);
        barMaxX = maxX;
        barMaxY = maxY;
        if (bar == null) {
            if (mouseBarMode == VirtualMousePreference.Mode.FOLLOW) viewport.endFixedPointerPan();
            viewport.clearMouseBarAdjustment();
            viewport.constrainOffset();
        }
        applyViewport();
    }

    private void setVirtualPointer(float targetX, float targetY) {
        virtualX = targetX;
        virtualY = targetY;
        applyViewport();
        notifyCursorPosition(false);
    }

    private void aimMouseBar() {
        if (virtualMouse != null && !Float.isNaN(virtualX)) {
            setHardwarePointerDevice(NO_MOUSE);
            if (gameMode || nativeTouchMovedPointer || x != virtualX || y != virtualY) {
                mouseInput.move(virtualX, virtualY);
            }
        }
    }

    void moveMouseBar(float dx, float dy) {
        if (virtualMouse == null || viewport.width() <= 0 || viewport.height() <= 0) return;
        setHardwarePointerDevice(NO_MOUSE);
        if (pointerPinned()) {
            viewport.panDesktop(-dx, -dy, fixedTipX, fixedTipY);
        } else {
            virtualX = Math.max(0, Math.min(1, virtualX + dx / viewport.width()));
            virtualY = Math.max(0, Math.min(1, virtualY + dy / viewport.height()));
        }
        applyViewport();
        aimMouseBar();
        notifyCursorPosition(false);
    }

    void dragMouseGrip(float dx, float dy) {
        if (virtualMouse == null || mouseBarMode == VirtualMousePreference.Mode.PINNED || (dx == 0 && dy == 0)) return;
        if (mouseBarMode == VirtualMousePreference.Mode.FOLLOW) {
            moveMouseBar(dx, dy);
            return;
        }
        manualBarX = virtualMouse.getTranslationX() + dx;
        manualBarY = virtualMouse.getTranslationY() + dy;
        layoutMouseBarButtons(mouseBarMaxY(viewport));
    }

    boolean nativeTouchEnabled() { return nativeTouch; }

    void setNativeTouch(boolean enabled) {
        boolean active = enabled && session.supportsNativeTouch();
        if (active == nativeTouch) return;
        releaseMouse();
        nativeTouch = active;
        if (active) {
            viewport.clearMouseBarAdjustment();
            viewport.constrainOffset();
        }
        cursor.invalidate();
    }

    void cancelContacts() {
        if (contacts.isEmpty()) return;
        contacts.clear();
        session.touch(new float[0]);
    }

    boolean acceptsGameTaps() {
        return gameMode && !nativeTouch && !pictureInPicture && !viewOnly
                && !session.isViewOnly() && session.supportsNativeTouch();
    }

    void sendGameTap(float px, float py) {
        if (!acceptsGameTaps() || !viewport.contains(px, py)) return;
        float nx = viewport.normalizedX(px), ny = viewport.normalizedY(py);
        viewport.recordPrimaryInput(ny);
        if (remoteFocusChanged != null) remoteFocusChanged.run();
        nativeTouchMovedPointer = true;
        session.touch(new float[]{0, 0, nx, ny});
        session.touch(new float[]{0, 2, nx, ny});
    }

    boolean handleNativeTouch(MotionEvent event) {
        if (!nativeTouch || pictureInPicture || isViewOnly() || !session.supportsNativeTouch()) return false;
        finishPendingClick();
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) { cancelContacts(); return true; }
        if (contacts.isEmpty() && action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_POINTER_DOWN) return true;
        int maxPointers = Math.min(event.getPointerCount(), 10);
        float[] frame = new float[4 * maxPointers];
        int size = 0;
        for (int i = 0; i < maxPointers; i++) {
            if (event.getToolType(i) != MotionEvent.TOOL_TYPE_FINGER) continue;
            if (size + 4 > frame.length) break;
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
            nativeTouchMovedPointer = true;
            session.touch(size == frame.length ? frame : java.util.Arrays.copyOf(frame, size));
        }
        return true;
    }

    void setHostCursor(int display, float hostX, float hostY) {
        if (hardwarePointerPositioned && (display != frameDisplay ||
                Math.abs(this.x - hostX) * frameWidth > 1 || Math.abs(this.y - hostY) * frameHeight > 1)) {
            hardwarePointerPositioned = false;
        }
        boolean changed = cursor.hostDisplay != display || cursor.hostX != hostX || cursor.hostY != hostY;
        cursor.hostDisplay = display;
        cursor.hostX = hostX;
        cursor.hostY = hostY;
        if (isViewOnly()) {
            if (changed) cursor.invalidate();
        } else if (changed || this.x != hostX || this.y != hostY) {
            syncHostCursor();
        }
    }

    private void syncHostCursor() {
        if (cursor.hostDisplay < 0 || cursor.hostDisplay != frameDisplay || isViewOnly() ||
                gameMode || nativeTouch || pointerPinned() || hardwarePointerDevice != NO_MOUSE ||
                mouseStrokeActive || penPointer >= 0 || mouseInput.hasPressedButton() ||
                SystemClock.uptimeMillis() < cursorEchoUntilMs()) return;
        x = virtualX = cursor.hostX;
        y = virtualY = cursor.hostY;
        mouseInput.setPosition(x, y);
        nativeTouchMovedPointer = false;
        notifyCursorPosition(false);
        cursor.invalidate();
    }

    private long localPointerUntil;
    private long cursorEchoUntilMs() { return localPointerUntil; }

    void refreshCursorVisibility() {
        if (mouseCaptureRequested && !canCaptureMouse()) releaseMouse();
        boolean hide = pictureInPicture || (gameMode && virtualMouse == null && session.supportsRelativeMouse());
        cursor.setVisibility(hide ? GONE : VISIBLE);
        cursor.updateHardwareIcon();
        cursor.invalidate();
    }

    void setGameMode(boolean active) {
        releaseMouse();
        if (active) setHardwarePointerDevice(NO_MOUSE);
        gameMode = active;
        captureOnMove = true;
        updateAutoKeyboardOnModeChange();
        refreshCursorVisibility();
        cursor.invalidate();
    }

    private void updateAutoKeyboardOnModeChange() { }

    boolean toggleGameMouse() { return toggleMouseCapture(); }

    void setFixedMousePointer(boolean value) {
        setMouseBarMode(value ? VirtualMousePreference.Mode.PINNED : VirtualMousePreference.Mode.MANUAL);
    }

    void setMouseBarMode(VirtualMousePreference.Mode mode) {
        if (mouseBarMode == mode) return;
        releaseMouse();
        mouseBarMode = mode;
        boolean pinned = mode == VirtualMousePreference.Mode.PINNED;
        if (virtualMouse != null && virtualMouse.getLayoutParams() != null) {
            int oldHeight = virtualMouse.getLayoutParams().height;
            virtualMouse.setPinned(pinned);
            barMaxY = Math.max(0, barMaxY + oldHeight - virtualMouse.getLayoutParams().height);
        }
        viewport.clearMouseBarAdjustment();
        boolean recentered = viewport.endFixedPointerPan();
        // A stale off-screen tip would pan the zoomed picture again when the bar reopens.
        if (recentered && virtualMouse == null) virtualX = virtualY = Float.NaN;
        applyViewport(recentered);
        if (recentered && !pinned && !gameMode && !nativeTouch && hardwarePointerDevice == NO_MOUSE && virtualMouse != null) {
            float nextX = virtualX;
            float nextY = viewport.clampMouseBarY(virtualY, viewport.visibleHeight() - 1);
            if (nextX != x || nextY != y) mouseInput.move(nextX, nextY);
        }
    }

    boolean pointerPinned() { return mouseBarMode == VirtualMousePreference.Mode.PINNED && virtualMouse != null; }

    private boolean relativeTouch() { return relative || pointerPinned(); }

    void setInvertWheel(boolean value) { invertWheel = value; }
    private int applyWheelInversion(int steps) { return invertWheel ? -steps : steps; }

    void setVirtualMouseReserve(float rightPx, float bottomPx) {
        if (!viewport.setVirtualMouseReserve(rightPx, bottomPx)) return;
        if (viewport.width() > 0 && viewport.height() > 0) {
            viewport.panForPointer(x, y, y, 0f, EDGE_FOLLOW_INSET_DP * density);
            applyViewport();
        }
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

    void setForceCursorVisible(boolean value) {
        if (forceCursorVisible == value) return;
        forceCursorVisible = value;
        cursor.invalidate();
    }

    float cursorScreenX() {
        return pointerPinned() ? fixedTipX
                : viewport.left() + ((virtualMouse != null && !Float.isNaN(virtualX)) ? virtualX : x) * viewport.width();
    }

    float cursorScreenY() {
        return pointerPinned() ? fixedTipY
                : viewport.top() + ((virtualMouse != null && !Float.isNaN(virtualY)) ? virtualY : y) * viewport.height();
    }

    /** Moves the remote cursor to match a screen-space point (e.g. when expanding the virtual mouse at a new spot). */
    void moveCursorToScreenPosition(float px, float py) {
        if (isViewOnly() || viewport.width() <= 0 || viewport.height() <= 0) return;
        if (!Float.isFinite(px) || !Float.isFinite(py)) return;
        x = viewport.normalizedX(px);
        y = viewport.normalizedY(py);
        virtualX = x;
        virtualY = y;
        mouseInput.move(x, y);
        notifyCursorPosition(false);
        cursor.invalidate();
    }

    boolean isViewOnly() { return viewOnly || session.isViewOnly(); }

    void setViewOnly(boolean value) {
        if (viewOnly == value) return;
        releaseMouse();
        viewOnly = value;
        updateGestureExclusion();
        cursor.invalidate();
    }

    void setRelative(boolean value) {
        releaseMouse();
        relative = value;
        lastTapTime = 0L;
        cursor.invalidate();
    }

    void setFixedPicture(boolean value) {
        twoFingerTap.cancel();
        viewport.setFixedPicture(value);
        applyViewport();
    }

    void setPictureInPicture(boolean value) {
        if (pictureInPicture == value) return;
        releaseMouse();
        pictureInPicture = value;
        updateGestureExclusion();
        refreshCursorVisibility();
        fit();
    }

    Rect pictureInPictureBounds() {
        Rect bounds = new Rect();
        video.getGlobalVisibleRect(bounds);
        return bounds;
    }

    void releaseMouse() {
        finishPendingClick();
        cancelTimers();
        mouseInput.releaseAll();
        if (mouseCaptureRequested) {
            mouseCaptureRequested = false;
            removeCallbacks(checkMouseCapture);
            releasePointerCapture();
            if (gameMode) setHardwarePointerDevice(NO_MOUSE);
            else {
                if (desktopControls != null) desktopControls.desktopCaptureChanged(false);
                cursor.invalidate();
            }
        }
        gameDeltaX = gameDeltaY = 0;
        endFinger();
        cancelPen();
        twoFingerTap.cancel();
        lastTapTime = -1;
        clearHardwarePress();
        wheelX = wheelY = 0;
        hardwarePointerPositioned = false;
        synthesizedWheel.reset();
        synthesizedWheelInside = false;
        cancelContacts();
        scrollAccumulator.reset();
        hardwareWheelAccumulator.reset();
        if (multiFinger) { viewport.finishGesture(); applyViewport(); }
        dragging = mouseStrokeActive = multiFinger = viewportPanActive = false;
        scroll.reset();
        suppressPointerGestureFlag = true;
    }

    private void cancelTimers() {
        gestureHandler.removeCallbacks(holdFinger);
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
        if (viewOnly || pictureInPicture || multiFinger || !(dragging || mouseInput.hasVirtualButton() || viewport.isZoomed())) {
            stopSurfaceEdgeGlide();
            return;
        }
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) { stopSurfaceEdgeGlide(); return; }
        float minTravelPx = SURFACE_EDGE_GLIDE_MIN_TRAVEL_DP * density;
        if (Math.hypot(px - fingerDownX, py - fingerDownY) < minTravelPx) {
            stopSurfaceEdgeGlide();
            return;
        }
        float zonePx = SURFACE_EDGE_GLIDE_ZONE_DP * density;
        float vx = 0f, vy = 0f;
        if (px <= zonePx && (px - fingerDownX) < -minTravelPx * 0.35f) {
            vx = (float) -(0.22f + 0.78f * Math.pow(Math.max(0f, zonePx - Math.max(0f, px)) / zonePx, 2));
        } else if (px >= w - zonePx && (px - fingerDownX) > minTravelPx * 0.35f) {
            vx = (float) (0.22f + 0.78f * Math.pow(Math.max(0f, Math.min(w, px) - (w - zonePx)) / zonePx, 2));
        }
        if (py <= zonePx && (py - fingerDownY) < -minTravelPx * 0.35f) {
            vy = (float) -(0.22f + 0.78f * Math.pow(Math.max(0f, zonePx - Math.max(0f, py)) / zonePx, 2));
        } else if (py >= h - zonePx && (py - fingerDownY) > minTravelPx * 0.35f) {
            vy = (float) (0.22f + 0.78f * Math.pow(Math.max(0f, Math.min(h, py) - (h - zonePx)) / zonePx, 2));
        }
        if (vx == 0f && vy == 0f) { stopSurfaceEdgeGlide(); return; }
        surfaceEdgeGlideVx = vx;
        surfaceEdgeGlideVy = vy;
        if (!surfaceEdgeGlideActive) {
            surfaceEdgeGlideActive = true;
            surfaceEdgeGlideLastMs = SystemClock.uptimeMillis();
            postOnAnimation(surfaceEdgeGlideTick);
        }
    }

    private boolean suppressPointerGestureFlag;

    private boolean suppressPointerGesture() {
        return suppressPointerGestureFlag || mouseInput.hasVirtualButton() || touchRevision != mouseInput.revision();
    }
    private long touchRevision;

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

    RemoteVideoView(Context context, Session session, boolean huaweiHonorInput) {
        super(context);
        this.session = session;
        this.huaweiHonorInput = huaweiHonorInput;
        density = context.getResources().getDisplayMetrics().density;
        dragSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        fingerTapRadius = 10 * density;
        penTapRadius = 2 * density;
        scrollStepPx = 16 * density;
        scroll = new TwoFingerScroll(scrollStepPx);
        twoFingerGesture = new TwoFingerGesture(14 * density, 18 * density);
        trackpadGesture = new TwoFingerGesture(14 * density, 18 * density);
        trackpadScroll = new TwoFingerScroll(scrollStepPx);
        twoFingerTap = new TwoFingerTap(10 * density);
        reloadMousePreferences(context.getSharedPreferences("settings", Context.MODE_PRIVATE));
        naturalScroll = PointerBallistics.loadNaturalScroll(context.getSharedPreferences("settings", Context.MODE_PRIVATE));

        synthesizedWheel = new SynthesizedMouseWheel(
                this, huaweiHonorInput,
                Math.round(SynthesizedMouseWheel.DEFAULT_STEP_DP * density),
                this::replaySynthesizedTouch,
                new SynthesizedMouseWheel.Listener() {
                    @Override public boolean atHardwarePointer(float downX, float downY) {
                        return hardwarePointerDevice != NO_MOUSE && acceptsHardwareMouse() &&
                                (hardwareDragDevice == NO_MOUSE || trackpadPress.isPending()) &&
                                !mouseInput.hasVirtualButton() && viewport.contains(downX, downY) &&
                                Math.abs(downX - (viewport.left() + x * viewport.width())) <= 1 &&
                                Math.abs(downY - (viewport.top() + y * viewport.height())) <= 1;
                    }
                    @Override public void onConfirmed(float downX, float downY) {
                        lastTapTime = -1;
                        if (trackpadPress.isPending()) clearHardwarePress();
                        synthesizedWheelInside = acceptsHardwareMouse() && viewport.contains(downX, downY);
                        if (synthesizedWheelInside && hardwarePointerDevice == NO_MOUSE) {
                            x = viewport.normalizedX(downX);
                            y = viewport.normalizedY(downY);
                        }
                    }
                    @Override public void onSteps(int steps) {
                        if (!synthesizedWheelInside || !acceptsHardwareMouse()) return;
                        RemoteMouseInput.WheelBackend backend = session.wheelBackend();
                        if (hardwarePointerPositioned && !nativeTouchMovedPointer && session.supportsRelativeMouse()) {
                            session.pointerRelative(7, 0, 0, applyWheelInversion(backend.verticalSteps(steps)));
                        } else {
                            float wx = virtualMouse != null && !Float.isNaN(virtualX) ? virtualX : x;
                            float wy = virtualMouse != null && !Float.isNaN(virtualY) ? virtualY : y;
                            mouseInput.wheelAt(wx, wy, 0, applyWheelInversion(steps), backend);
                        }
                    }
                });

        mouseInput = new RemoteMouseInput(this::sendMouse);
        mouseInput.relativeMotion = (dx, dy, dtMs) -> moveDirectBallistic(dx, dy, dtMs, false);
        mouseInput.directPixelMotion = this::moveDirectScreenDelta;

        setBackgroundColor(Color.BLACK);
        video = new SurfaceView(context);
        video.getHolder().addCallback(this);
        addView(video, new LayoutParams(1, 1, Gravity.CENTER));
        cursor = new Cursor(context);
        // Keep input in container coordinates so transforms never move its hit area.
        addView(cursor, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        mouseInput.aimVirtualPointer = this::aimMouseBar;
        mouseInput.buttonStateChanged = () -> {
            if (!relative && !forceCursorVisible && !hardwareHovering) cursor.invalidate();
        };

        cursor.setOnHoverListener((v, event) -> {
            if (isPen(event, 0)) return handleGenericPenHover(event);
            if (!isMouse(event)) return false;
            return hardwareHover(event);
        });
        cursor.setOnGenericMotionListener((v, event) -> handleCursorGenericMotion(event));
        setContentDescription(L10n.tr("远程桌面触控区域"));
    }

    private void replaySynthesizedTouch(MotionEvent e) {
        touch(e);
    }

    private boolean handleGenericPenHover(MotionEvent event) {
        int action = event.getActionMasked();
        if (penPointer < 0 && pendingClickRelease == null && !isViewOnly() && !pictureInPicture && !gameMode
                && (action == MotionEvent.ACTION_HOVER_ENTER || action == MotionEvent.ACTION_HOVER_MOVE)
                && viewport.contains(event.getX(), event.getY())) {
            if (mouseCaptureRequested) releaseMouse();
            setHardwarePointerDevice(event.getDeviceId());
            updateAbsoluteCursor(event.getX(), event.getY(), false);
        }
        return true;
    }

    private boolean handleCursorGenericMotion(MotionEvent event) {
        if (isPen(event, 0)) return handleGenericPenHover(event);
        if (isRawTouchpadScroll(event)) return false; // Let the session window handle focused input.
        if (isMouse(event)) return hardwareMouse(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_SCROLL) {
            float delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (delta != 0 && !isViewOnly()) {
                sendMouse(cursorTargetX(), cursorTargetY(), 7, delta > 0 ? 1 : -1, false);
            }
        }
        return true;
    }

    private float cursorTargetX() {
        return pointerPinned() ? activeViewportX() : virtualMouse != null && !Float.isNaN(virtualX) ? virtualX : x;
    }

    private float cursorTargetY() {
        return pointerPinned() ? activeViewportY() : virtualMouse != null && !Float.isNaN(virtualY) ? virtualY : y;
    }

    private float activeViewportX() {
        return viewport.width() > 0 ? (fixedTipX - viewport.left()) / viewport.width() : x;
    }

    private float activeViewportY() {
        return viewport.height() > 0 ? (fixedTipY - viewport.top()) / viewport.height() : y;
    }

    void videoSize(int width, int height) { videoSize(width, height, 0); }

    void videoSize(int width, int height, int display) {
        if (width <= 0 || height <= 0) return;
        boolean displayChanged = display != frameDisplay;
        if (displayChanged || width != frameWidth || height != frameHeight) hardwarePointerPositioned = false;
        frameDisplay = display;
        frameWidth = width;
        frameHeight = height;
        fit();
        if (displayChanged) syncHostCursor();
    }

    void resetViewport() {
        releaseMouse();
        frameDisplay = -1;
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
        Bitmap created = null;
        try {
            created = Bitmap.createBitmap(RemotePreviewStore.WIDTH, RemotePreviewStore.HEIGHT, Bitmap.Config.ARGB_8888);
            final Bitmap image = created;
            PixelCopy.request(video.getHolder().getSurface(), previewCrop(frameWidth, frameHeight), image, result -> {
                if (result == PixelCopy.SUCCESS) completion.accept(image);
                else { image.recycle(); completion.accept(null); }
            }, new Handler(Looper.getMainLooper()));
        } catch (RuntimeException | OutOfMemoryError error) {
            if (created != null) created.recycle();
            completion.accept(null);
        }
    }

    private void fit() {
        twoFingerTap.cancel();
        if (getWidth() == 0 || getHeight() == 0) return;
        RemoteViewport active = pictureInPicture ? pictureInPictureViewport : viewport;
        boolean resized = active.fit(getWidth(), getHeight(), frameWidth, frameHeight);
        video.setLayoutParams(new LayoutParams(active.baseWidth(), active.baseHeight(), Gravity.CENTER));
        applyViewport(resized);
    }

    private void applyViewport() { applyViewport(false); }

    private void applyViewport(boolean clampPointer) {
        RemoteViewport active = pictureInPicture ? pictureInPictureViewport : viewport;
        if (!active.isFittedTo(getWidth(), getHeight())) return;
        if (!pictureInPicture) {
            boolean fittedLandscape = getWidth() > getHeight() && active.scale() == 1;
            if (fittedLandscape && !landscapeAtFit && mouseBarMode == VirtualMousePreference.Mode.PINNED) active.resetTransform();
            landscapeAtFit = fittedLandscape;
        }
        if (virtualMouse != null && !pictureInPicture && !desktopMouseCaptured()
                && virtualMouse.getLayoutParams() != null && active.width() > 0) {
            float maxY = mouseBarMaxY(active);
            float density = getResources().getDisplayMetrics().density;
            if (mouseBarMode == VirtualMousePreference.Mode.PINNED) {
                float offsetX = uiCoupledOffsetX(virtualMouse);
                float margin = Math.max(uiMargin(), barMinX);
                float barW = uiDp(VirtualMouseBar.WIDTH_DP);
                float barX = bound(Math.min(barMaxX, getWidth() - barW - margin), margin, Math.max(margin, Math.min(barMaxX, getWidth() - margin)));
                float barY = bound(maxY, Math.max(margin, barMinY), Math.max(Math.max(margin, barMinY), maxY));
                fixedTipX = barX + offsetX;
                fixedTipY = Math.max(margin, barY - virtualMouse.pointerLift + Math.abs(uiOffsetY(virtualMouse)));
                virtualX = active.normalizedX(fixedTipX);
                virtualY = active.normalizedY(fixedTipY);
                virtualMouse.setTranslationX(barX);
                virtualMouse.setTranslationY(barY);
            } else {
                if (Float.isNaN(virtualX)) {
                    float tipMaxY = Math.max(0, maxY - virtualMouse.pointerLift);
                    virtualX = active.normalizedX(barMaxX - 8 * density);
                    virtualY = active.normalizedY(tipMaxY - 16 * density);
                }
                if (mouseBarMode == VirtualMousePreference.Mode.FOLLOW) {
                    float offsetX = uiOffsetX(virtualMouse);
                    float offsetY = uiOffsetY(virtualMouse);
                    float projectedX = active.left() + virtualX * active.width();
                    float projectedY = active.top() + virtualY * active.height();
                    float tipX = Math.max(barMinX, Math.min(getWidth() - 1, projectedX));
                    float tipY = Math.max(Math.max(0, barMinY), Math.min(Math.max(0, active.visibleHeight() - 1), projectedY));
                    active.panDesktop(tipX - projectedX, tipY - projectedY, tipX, tipY);
                    virtualMouse.setTranslationX(bound(projectedX - offsetX, barMinX, Math.max(barMinX, getWidth() - virtualMouse.getWidth())));
                    virtualMouse.setTranslationY(bound(projectedY - liftOffset(virtualMouse) - offsetY, barMinY, Math.max(barMinY, maxY)));
                } else {
                    float maxPointerX = getWidth() - 1;
                    float maxPointerY = nativeTouch ? Math.max(0, active.visibleHeight() - 1)
                            : maxY + virtualMouse.getLayoutParams().height;
                    if (nativeTouch || clampPointer || hardwarePointerDevice != NO_MOUSE) {
                        virtualX = active.clampMouseBarX(virtualX, maxPointerX);
                        virtualY = active.clampMouseBarY(virtualY, maxPointerY);
                    } else {
                        active.fitMouseBar(virtualX, virtualY, maxPointerX, maxPointerY);
                    }
                    layoutMouseBarButtons(maxY);
                }
            }
        }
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

    private float uiMargin() { return density * 6f; }
    private float uiOffsetX(VirtualMouseBar bar) { return uiCoupledOffsetX(bar); }
    private float uiCoupledOffsetX(VirtualMouseBar bar) {
        // Mirror SessionControls coupled offset without exposing private fields.
        android.content.res.Configuration config = getResources().getConfiguration();
        float shortSideDp = config.screenWidthDp > 0 && config.screenHeightDp > 0
                ? Math.min(config.screenWidthDp, config.screenHeightDp)
                : Math.min(getResources().getDisplayMetrics().widthPixels, getResources().getDisplayMetrics().heightPixels)
                        / Math.max(1f, density);
        boolean compactPhone = shortSideDp < 540f;
        float tinyScale = compactPhone && shortSideDp < 350f ? Math.max(0.55f, shortSideDp / 360f) : 1f;
        return (compactPhone ? 10f : 12f) * tinyScale * density;
    }
    private float uiOffsetY(VirtualMouseBar bar) { return -2f * density; }
    private float liftOffset(VirtualMouseBar bar) { return bar.pointerLift; }

    private static float bound(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private float mouseBarMaxY(RemoteViewport active) {
        float gap = 6 * getResources().getDisplayMetrics().density;
        int barHeight = virtualMouse.getLayoutParams() != null ? virtualMouse.getLayoutParams().height : uiDp(VirtualMouseBar.HEIGHT_DP);
        return Math.max(0, Math.min(barMaxY, active.visibleHeight() - barHeight - gap));
    }

    private int uiDp(int dp) { return Math.round(dp * density); }

    private void layoutMouseBarButtons(float maxY) {
        if (virtualMouse == null) return;
        float barX = Float.isNaN(manualBarX) ? barMaxX : manualBarX;
        float barY = Float.isNaN(manualBarY) ? maxY : manualBarY;
        float barW = virtualMouse.getLayoutParams() != null ? virtualMouse.getLayoutParams().width : uiDp(VirtualMouseBar.WIDTH_DP);
        float minX = Math.max(density * 6f, barMinX), minY = Math.max(density * 6f, barMinY);
        float maxBarX = Math.max(minX, getWidth() - barW - density * 6f);
        virtualMouse.setTranslationX(bound(barX, minX, Math.max(minX, Math.min(maxBarX, barMaxX))));
        virtualMouse.setTranslationY(bound(barY, minY, Math.max(minY, maxY)));
    }

    private void finishPendingClick() {
        if (pendingClickRelease == null) return;
        gestureHandler.removeCallbacks(pendingClickRelease);
        Runnable action = pendingClickRelease;
        pendingClickRelease = null;
        action.run();
    }

    private void sendMouse(float x, float y, int flag, int wheel, boolean clickRelease) {
        if (isViewOnly()) return;
        finishPendingClick();
        if (flag == 7) wheel = applyWheelInversion(wheel);
        if (gameMode && (virtualMouse == null || (mouseCaptureRequested && flag != 0))) {
            if (flag != 0) session.pointerRelative(flag, 0, 0, wheel);
            return;
        }
        if (flag == 0) nativeTouchMovedPointer = false;
        localPointerUntil = SystemClock.uptimeMillis() + CURSOR_ECHO_MS;
        if (flag != 0) lastTapTime = -1;
        this.x = x;
        this.y = y;
        if (flag == 1) viewport.recordPrimaryInput(y);
        if ((flag == 1 || flag == 3 || flag == 5) && remoteFocusChanged != null) remoteFocusChanged.run();
        if (flag >= 1 && flag <= 6) pulseCursor();
        // Leave physical mouse buttons and accessibility-injected taps alone.
        if (clickRelease && (penPointer >= 0 ||
                (fingerDown != null && fingerDown.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER))) {
            final float releaseX = x, releaseY = y;
            pendingClickRelease = () -> {
                pendingClickRelease = null;
                session.releaseCompatibilityClick(releaseX, releaseY);
            };
            long deadline = leftDownTime + MIN_CLICK_MS;
            if (SystemClock.uptimeMillis() >= deadline) finishPendingClick();
            else gestureHandler.postAtTime(pendingClickRelease, deadline);
        } else {
            session.pointer(x, y, flag, wheel);
            if (flag == 1) leftDownTime = SystemClock.uptimeMillis();
        }
        notifyCursorPosition(false);
        cursor.invalidate();
    }

    void setAutoCaptureDesktopMouse(boolean enabled) { autoCaptureDesktopMouse = enabled; }

    void setImmersiveSession(boolean enabled) {
        immersiveSession = enabled;
        sessionGestureExclusion = enabled;
        if (!enabled && !gameMode && mouseCaptureRequested) releaseMouse();
        updateGestureExclusion();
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

    @SuppressWarnings("deprecation")
    private void updateGestureExclusion(WindowInsets insets) {
        if (Build.VERSION.SDK_INT < 29) return;
        // 个人定制：放开全屏左右边缘系统手势排除区，避免全面屏侧滑返回手势被拦截成移动鼠标
        setSystemGestureExclusionRects(java.util.Collections.emptyList());
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        twoFingerTap.cancel();
        updateGestureExclusion();
        cancelPen();
        cancelContacts();
        post(this::fit);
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
        if (relative || forceCursorVisible || hardwareHovering || dragging || mouseInput.hasAnyButton()) {
            showCursorImmediately();
            return;
        }
        handler.postDelayed(autoHideCursorRunnable, delayMs);
    }

    private void fadeOutDirectCursor() {
        if (relative || forceCursorVisible || hardwareHovering || dragging || mouseInput.hasAnyButton()) return;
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

    private void pulseCursor() {
        showCursorImmediately();
        clickPulseUntilMs = SystemClock.uptimeMillis() + CLICK_PULSE_MS;
        cursor.invalidate();
        cursor.postInvalidateDelayed(CLICK_PULSE_MS + 16L);
    }

    private boolean containsWithEdgeTolerance(float px, float py) {
        if (viewport.width() <= 0 || viewport.height() <= 0) return false;
        float tol = 16f * density;
        return px >= viewport.left() - tol && px <= viewport.left() + viewport.width() + tol
                && py >= viewport.top() - tol && py <= viewport.top() + viewport.height() + tol;
    }

    private void moveDirectScreenDelta(float dxPx, float dyPx, long dtMs) {
        if (pictureInPicture || viewport.width() <= 0 || viewport.height() <= 0 || isViewOnly()) return;
        if (!Float.isFinite(dxPx) || !Float.isFinite(dyPx) || (dxPx == 0f && dyPx == 0f)) return;
        float safeDensity = density > 0f ? density : 1f;
        float distDp = (float) Math.hypot(dxPx, dyPx) / safeDensity;
        palmSpeedDpPerMs = PointerBallistics.smoothSpeedDpPerMs(palmSpeedDpPerMs, distDp, dtMs);
        float mult = PointerBallistics.palmDragMultiplier(palmSpeedDpPerMs, pointerSensitivity, pointerAcceleration);
        float scaledDx = dxPx * mult, scaledDy = dyPx * mult;
        float nextX = bound(x + scaledDx / viewport.width(), 0f, 1f);
        float nextY = bound(y + scaledDy / viewport.height(), 0f, 1f);
        viewport.panForPointer(nextX, nextY, y, scaledDy, EDGE_FOLLOW_INSET_DP * density);
        applyViewport();
        mouseInput.move(nextX, nextY);
        notifyCursorPosition(false);
    }

    private void moveDirectBallistic(float rawDx, float rawDy, long dtMs, boolean fromScreenTouch) {
        if (pictureInPicture || viewport.width() <= 0 || viewport.height() <= 0 || isViewOnly()) return;
        if (!Float.isFinite(rawDx) || !Float.isFinite(rawDy) || (rawDx == 0f && rawDy == 0f)) return;
        float safeDensity = density > 0f ? density : 1f;
        float distDp = (float) Math.hypot(rawDx, rawDy) / safeDensity;
        smoothedSpeedDpPerMs = PointerBallistics.smoothSpeedDpPerMs(smoothedSpeedDpPerMs, distDp, dtMs);
        float mult = PointerBallistics.effectiveMultiplierForSpeed(smoothedSpeedDpPerMs, pointerSensitivity, pointerAcceleration);
        float dx = rawDx * mult, dy = rawDy * mult;
        if (dx == 0f && dy == 0f) return;
        float nextX = bound(x + dx / viewport.width(), 0f, 1f);
        float nextY = bound(y + dy / viewport.height(), 0f, 1f);
        viewport.panForPointer(nextX, nextY, y, dy, EDGE_FOLLOW_INSET_DP * density);
        applyViewport();
        mouseInput.move(nextX, nextY);
        notifyCursorPosition(fromScreenTouch);
    }

    private void moveRelativeCapture(float dx, float dy) {
        if (pictureInPicture || viewport.width() <= 0 || viewport.height() <= 0) return;
        if (!Float.isFinite(dx) || !Float.isFinite(dy) || (dx == 0 && dy == 0)) return;
        boolean captured = desktopMouseCaptured();
        float nextX = bound(x + dx / viewport.width(), 0, 1);
        float nextY = bound(y + dy / viewport.height(), 0, 1);
        viewport.panForPointer(nextX, nextY, EDGE_FOLLOW_INSET_DP * density);
        if (captured) {
            nextX = viewport.clampMouseBarX(nextX, getWidth());
            nextY = viewport.clampMouseBarY(nextY, viewport.visibleHeight());
        }
        if (!captured || viewport.isZoomed()) applyViewport();
        mouseInput.move(nextX, nextY);
    }

    private boolean usesRelativeMotion(MotionEvent event) {
        return relativeTouch() && !isMouse(event);
    }

    static boolean isMouse(MotionEvent event) {
        if (event == null || event.getPointerCount() <= 0) return false;
        return event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE ||
            event.isFromSource(InputDevice.SOURCE_MOUSE);
    }

    private static boolean isRawTouchpadScroll(MotionEvent event) {
        return event.getActionMasked() == MotionEvent.ACTION_SCROLL &&
                event.isFromSource(InputDevice.SOURCE_TOUCHPAD) && !event.isFromSource(InputDevice.SOURCE_CLASS_POINTER);
    }

    boolean forwardRawTouchpadScroll(MotionEvent event) {
        return isRawTouchpadScroll(event) && acceptsHardwareMouse() && hardwareMouse(event);
    }

    private boolean updateAbsoluteCursor(float px, float py, boolean allowEdgePan) {
        if (isViewOnly() || viewport.width() <= 0 || viewport.height() <= 0) return false;
        if (allowEdgePan && (px != lastX || py != lastY) && !pointerPinned()
                && viewport.panForAbsolutePointer(px, py, EDGE_FOLLOW_INSET_DP * density)) {
            applyViewport();
        }
        x = viewport.normalizedX(px);
        y = viewport.normalizedY(py);
        lastX = px;
        lastY = py;
        if (virtualMouse != null && !hardwareHovering) {
            virtualX = x;
            virtualY = y;
        }
        mouseInput.move(x, y);
        notifyCursorPosition(false);
        cursor.invalidate();
        return true;
    }
    private float lastX, lastY;

    private boolean hardwareHover(MotionEvent event) {
        hardwareHovering = true;
        showCursorImmediately();
        if (isViewOnly()) return true;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_HOVER_EXIT) {
            hardwareHovering = false;
            if (!relative && !forceCursorVisible) scheduleDirectCursorHide(DIRECT_CURSOR_HIDE_DELAY_MS);
            cursor.updateHardwareIcon();
            return true;
        }
        if (viewport.contains(event.getX(), event.getY()) && !mouseCaptureRequested) {
            updateAbsoluteCursor(event.getX(), event.getY(), action == MotionEvent.ACTION_HOVER_MOVE);
        }
        return true;
    }

    private void point(MotionEvent e) {
        if (gameMode || e.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT) return;
        float px = e.getX(), py = e.getY();
        int action = e.getActionMasked();
        boolean touchpad = usesRelativeMotion(e) || mouseInput.hasVirtualButton();
        if (!touchpad && !containsWithEdgeTolerance(px, py)) return;
        setHardwarePointerDevice(isMouse(e) ? e.getDeviceId() : NO_MOUSE);
        if (touchpad) {
            if (action == MotionEvent.ACTION_MOVE) {
                moveDirectBallistic(px - lastX, py - lastY, Math.max(1L, e.getEventTime() - lastFingerMoveMs), true);
                lastFingerMoveMs = e.getEventTime();
            }
            lastX = px;
            lastY = py;
            return;
        }
        if ((action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_HOVER_MOVE) && !pointerPinned()) {
            viewport.panForAbsolutePointer(px, py, EDGE_FOLLOW_INSET_DP * density);
        }
        float targetX = viewport.normalizedX(px);
        float targetY = viewport.normalizedY(py);
        if (lastTapTime >= 0 && e.getEventTime() >= lastTapTime && e.getEventTime() - lastTapTime <= 300
                && Math.hypot((targetX - lastTapX) * viewport.width(), (targetY - lastTapY) * viewport.height()) <= fingerTapRadius) {
            targetX = lastTapX;
            targetY = lastTapY;
        }
        x = targetX;
        y = targetY;
        lastX = px;
        lastY = py;
        if (virtualMouse != null && !isMouse(e)) {
            virtualX = x;
            virtualY = y;
            aimMouseBar();
            applyViewport();
            return;
        }
        mouseInput.move(x, y);
        notifyCursorPosition(false);
        cursor.invalidate();
    }

    private void pointAbsoluteHardware(MotionEvent e) {
        if (!isViewOnly() && e.getActionMasked() == MotionEvent.ACTION_DOWN && !viewport.contains(e.getX(), e.getY())) return;
        setHardwarePointerDevice(NO_MOUSE);
        updateAbsoluteCursor(e.getX(), e.getY(), true);
    }

    private void click(int down, int up) { mouseInput.click(down, up); }

    private void fireRightClickWithFeedback() {
        int haptic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? HapticFeedbackConstants.CONTEXT_CLICK : HapticFeedbackConstants.LONG_PRESS;
        performHapticFeedback(haptic);
        pulseCursor();
        click(3, 4);
    }

    void setHardwarePointerDevice(int device) {
        if (hardwarePointerDevice == device) return;
        hardwarePointerDevice = device;
        physicalMouse = false;
        hardwarePointerPositioned = false;
        cursor.updateHardwareIcon();
        wheelX = wheelY = 0;
        cursor.invalidate();
    }

    void inputDeviceRemoved(int id) {
        if (mouseCaptureRequested && hardwarePointerDevice == id) releaseMouse();
        if (penDevice == id) cancelPen();
        mouseInput.backButtonUp(id);
        mouseInput.hoverMiddleUp(id);
        if (hardwarePointerDevice == id) setHardwarePointerDevice(NO_MOUSE);
        if (hardwareDragDevice == id) {
            mouseInput.hardwareButtons(0);
            clearHardwarePress();
        }
    }

    private void clearHardwarePress() {
        discardTrackpadMove();
        trackpadScrollEndTime = -1;
        if (trackpadPress == TrackpadPress.SYSTEM_SWIPE) wheelX = wheelY = 0;
        hardwareDragDevice = NO_MOUSE;
        trackpadPress = TrackpadPress.NONE;
        buttonsMissingFromState = 0;
    }

    private void pressTrackpadPrimary() {
        float startX = viewport.normalizedX(trackpadDownX);
        float startY = viewport.normalizedY(trackpadDownY);
        if (x != startX || y != startY) mouseInput.move(startX, startY);
        mouseInput.hardwareButtons(MotionEvent.BUTTON_PRIMARY);
    }

    private void discardTrackpadMove() {
        if (pendingTrackpadMove == null) return;
        removeCallbacks(startTrackpadDrag);
        pendingTrackpadMove.recycle();
        pendingTrackpadMove = null;
    }

    private void flushTrackpadMove() {
        if (pendingTrackpadMove == null) return;
        if (trackpadPress == TrackpadPress.PENDING && acceptsHardwareMouse()) {
            pressTrackpadPrimary();
            trackpadPress = TrackpadPress.DRAGGING;
            updateAbsoluteCursor(pendingTrackpadMove.getX(), pendingTrackpadMove.getY(), true);
        }
        discardTrackpadMove();
    }

    private void addHardwareWheel(float dx, float dy) {
        if (!Float.isFinite(dx) || !Float.isFinite(dy)) return;
        wheelX += dx;
        wheelY += dy;
        int stepsX = (int) wheelX, stepsY = (int) wheelY;
        float wx = cursorTargetX(), wy = cursorTargetY();
        if (gameMode) mouseInput.wheel(stepsX, stepsY, session.wheelBackend());
        else mouseInput.wheelAt(wx, wy, stepsX, stepsY, session.wheelBackend());
        wheelX -= stepsX;
        wheelY -= stepsY;
    }

    private void beginTrackpadScroll(TrackpadPress mode) {
        discardTrackpadMove();
        if (trackpadPress == TrackpadPress.DRAGGING) mouseInput.hardwareButtons(0);
        if (mode == TrackpadPress.SYSTEM_SWIPE || trackpadPress == TrackpadPress.SYSTEM_SWIPE) wheelX = wheelY = 0;
        trackpadPress = mode;
    }

    private void beginTrackpadScroll(TrackpadPress mode, float focusX, float focusY) {
        beginTrackpadScroll(mode);
        trackpadScroll.reset();
        trackpadFocusX = focusX;
        trackpadFocusY = focusY;
    }

    private void scrollTrackpadContacts(MotionEvent event) {
        if (event.getPointerCount() < 2) return;
        int first = event.getPointerId(0) < event.getPointerId(1) ? 0 : 1;
        int second = 1 - first;
        float x0 = event.getX(first), y0 = event.getY(first);
        float x1 = event.getX(second), y1 = event.getY(second);
        float focusX = (x0 + x1) / 2, focusY = (y0 + y1) / 2;
        if (trackpadPress != TrackpadPress.CONTACTS || event.getActionMasked() != MotionEvent.ACTION_MOVE) {
            beginTrackpadScroll(TrackpadPress.CONTACTS, focusX, focusY);
            trackpadGesture.begin(2, x0, y0, x1, y1);
        } else if (trackpadGesture.update(x0, y0, x1, y1) == TwoFingerGesture.Mode.SCROLL) {
            scrollTrackpadTo(focusX, focusY);
        }
    }

    private void scrollTrackpadTo(float focusX, float focusY) {
        trackpadScroll.add(trackpadFocusX - focusX, focusY - trackpadFocusY);
        trackpadFocusX = focusX;
        trackpadFocusY = focusY;
        mouseInput.wheelAt(cursorTargetX(), cursorTargetY(), trackpadScroll.takeHorizontal(), trackpadScroll.takeVertical(),
                session.wheelBackend());
    }

    private boolean withinTrackpadSlop(MotionEvent event) {
        return Math.hypot(event.getX() - trackpadDownX, event.getY() - trackpadDownY) <= dragSlop;
    }

    private void scrollTrackpadFinger(MotionEvent event) {
        if (trackpadPress == TrackpadPress.FINGER_PENDING) {
            if (!HuaweiHonorInputCompat.isTouchpadFinger(event)) {
                trackpadPress = TrackpadPress.PENDING;
                return;
            }
            if (withinTrackpadSlop(event)) return;
            beginTrackpadScroll(TrackpadPress.FINGER_SCROLL, trackpadDownX, trackpadDownY);
        }
        scrollTrackpadTo(event.getX(), event.getY());
    }

    private void scrollClassifiedSwipe(MotionEvent event) {
        if (Build.VERSION.SDK_INT < 34) return;
        float dx = event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE);
        float dy = event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE);
        for (int i = 0; i < event.getHistorySize(); i++) {
            dx += event.getHistoricalAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, i);
            dy += event.getHistoricalAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, i);
        }
        addHardwareWheel(dx / scrollStepPx, -dy / scrollStepPx);
    }

    private boolean handleTouchpadSwipe(MotionEvent event) {
        int action = event.getActionMasked(), device = event.getDeviceId();
        boolean classified = Build.VERSION.SDK_INT >= 34 &&
                event.getClassification() == MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE;
        if (action == MotionEvent.ACTION_DOWN) {
            if ((!classified && event.getPointerCount() < 2) || event.getButtonState() != 0) return false;
            mouseInput.hardwareButtons(0);
            clearHardwarePress();
            if (!viewport.contains(event.getX(), event.getY())) return true;
            hardwareDragDevice = device;
            setHardwarePointerDevice(device);
            hardwarePointerPositioned = false;
            x = viewport.normalizedX(event.getX());
            y = viewport.normalizedY(event.getY());
        } else {
            if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_POINTER_DOWN &&
                    action != MotionEvent.ACTION_POINTER_UP && action != MotionEvent.ACTION_UP &&
                    action != MotionEvent.ACTION_CANCEL) return false;
            if (hardwareDragDevice != device) return classified || event.getPointerCount() > 1;
            if (trackpadPress == TrackpadPress.NONE || event.getButtonState() != 0) return false;
            if (!classified && event.getPointerCount() < 2 &&
                    (trackpadPress.isPending() || trackpadPress == TrackpadPress.DRAGGING)) return false;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean scrolled = action == MotionEvent.ACTION_UP && trackpadPress == TrackpadPress.FINGER_SCROLL;
            mouseInput.hardwareButtons(0);
            clearHardwarePress();
            if (scrolled) trackpadScrollEndTime = event.getEventTime();
        } else if (trackpadPress == TrackpadPress.WHEEL_ONLY) {
            return true;
        } else if (classified || trackpadPress == TrackpadPress.SYSTEM_SWIPE) {
            if (trackpadPress != TrackpadPress.SYSTEM_SWIPE) beginTrackpadScroll(TrackpadPress.SYSTEM_SWIPE);
            if (action == MotionEvent.ACTION_MOVE) scrollClassifiedSwipe(event);
        } else if (event.getPointerCount() == 2 && action != MotionEvent.ACTION_POINTER_UP) {
            scrollTrackpadContacts(event);
        } else {
            beginTrackpadScroll(TrackpadPress.WHEEL_ONLY);
        }
        return true;
    }

    private boolean acceptsHardwareMouse() {
        return hasWindowFocus() && !isViewOnly() && !pictureInPicture && !gameMode;
    }

    private boolean canCaptureMouse() {
        if (pictureInPicture || isViewOnly() || !isShown() || !hasWindowFocus()) return false;
        if (gameMode) return session.supportsRelativeMouse();
        return immersiveSession && frameDisplay >= 0 && physicalMouse &&
                !mouseStrokeActive && penPointer < 0 && contacts.isEmpty() &&
                (desktopControls == null || desktopControls.allowsMouseCapture());
    }

    boolean mouseCaptured() { return mouseCaptureRequested && hasPointerCapture(); }

    boolean desktopMouseCaptured() { return !gameMode && mouseCaptured(); }

    void visibleDesktopBounds(Rect bounds) {
        bounds.set(Math.round(viewport.left()), Math.round(viewport.top()),
                Math.round(viewport.left() + viewport.width()), Math.round(viewport.top() + viewport.height()));
        if (!bounds.intersect(0, 0, getWidth(), viewport.visibleHeight())) bounds.setEmpty();
    }

    private float capturedX() {
        return Math.min(getWidth() - 1, viewport.left() + Math.min(viewport.width() - 1, x * viewport.width()));
    }

    private float capturedY() {
        return Math.min(viewport.visibleHeight() - 1, viewport.top() + Math.min(viewport.height() - 1, y * viewport.height()));
    }

    boolean releaseMouseCapture() {
        if (!mouseCaptureRequested) return false;
        captureOnMove = false;
        releaseMouse();
        return true;
    }

    boolean toggleMouseCapture() {
        if (releaseMouseCapture()) return true;
        if (!canCaptureMouse() || (!gameMode && (hardwareDragDevice != NO_MOUSE || mouseInput.hasPressedButton())))
            return false;
        setFocusableInTouchMode(true);
        if (!requestFocus()) return false;
        captureOnMove = !gameMode;
        if (gameMode) mouseInput.releaseAll();
        mouseCaptureRequested = true;
        requestPointerCapture();
        postDelayed(checkMouseCapture, 1000);
        return true;
    }

    private static boolean isPhysicalMouse(MotionEvent event) {
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE) ||
                event.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE) return false;
        InputDevice device = event.getDevice();
        return device == null || !device.supportsSource(InputDevice.SOURCE_TOUCHPAD);
    }

    boolean gameMouseEvent(MotionEvent event) {
        if (!gameMode || !isMouse(event) || !session.supportsRelativeMouse()) return false;
        int action = event.getActionMasked();
        if (!mouseCaptureRequested && (action == MotionEvent.ACTION_DOWN ||
                (captureOnMove && action == MotionEvent.ACTION_HOVER_MOVE)) &&
                viewport.contains(event.getX(), event.getY())) {
            if (toggleMouseCapture()) setHardwarePointerDevice(event.getDeviceId());
        }
        return true;
    }

    @Override public void onPointerCaptureChange(boolean captured) {
        super.onPointerCaptureChange(captured);
        removeCallbacks(checkMouseCapture);
        if (!captured) {
            if (mouseCaptureRequested) releaseMouse();
        } else if (!mouseCaptureRequested || !canCaptureMouse() || !isFocused()) {
            if (mouseCaptureRequested) releaseMouse();
            else releasePointerCapture();
        } else {
            if (!gameMode) {
                if (viewport.endFixedPointerPan()) applyViewport();
                if (desktopControls != null) desktopControls.desktopCaptureChanged(true);
                cursor.invalidate();
            }
            if (gameMode || !desktopCaptureHintShown) {
                Toast.makeText(getContext(), L10n.tr("按 Ctrl+Alt+Enter 或轻点悬浮球释放鼠标"), Toast.LENGTH_SHORT).show();
                if (!gameMode) desktopCaptureHintShown = true;
            }
        }
    }

    @Override protected void onFocusChanged(boolean focused, int direction, Rect previous) {
        super.onFocusChanged(focused, direction, previous);
        if (!focused && mouseCaptureRequested) releaseMouse();
    }

    private void sendCapturedMotion(MotionEvent event) {
        boolean mouse = event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE);
        int axisX = mouse ? MotionEvent.AXIS_X : MotionEvent.AXIS_RELATIVE_X;
        int axisY = mouse ? MotionEvent.AXIS_Y : MotionEvent.AXIS_RELATIVE_Y;
        float dx = event.getAxisValue(axisX), dy = event.getAxisValue(axisY);
        for (int i = 0; i < event.getHistorySize(); i++) {
            dx += event.getHistoricalAxisValue(axisX, i);
            dy += event.getHistoricalAxisValue(axisY, i);
        }
        if (!Float.isFinite(dx) || !Float.isFinite(dy)) return;
        if (!gameMode) {
            moveRelativeCapture(dx, dy);
            return;
        }
        dx += gameDeltaX;
        dy += gameDeltaY;
        gameDeltaX = dx % 1;
        gameDeltaY = dy % 1;
        if ((int) dx != 0 || (int) dy != 0) session.pointerRelative(0, (int) dx, (int) dy, 0);
    }

    @Override public boolean onCapturedPointerEvent(MotionEvent event) {
        if (!mouseCaptured()) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL || !canCaptureMouse()) {
            releaseMouse();
            return true;
        }
        if (!gameMode && event.isFromSource(InputDevice.SOURCE_TOUCHPAD)) {
            releaseMouseCapture();
            return true;
        }
        int device = event.getDeviceId();
        if (hardwarePointerDevice != device) {
            mouseInput.hardwareButtons(0);
            clearHardwarePress();
            setHardwarePointerDevice(device);
            physicalMouse = !gameMode;
            gameDeltaX = gameDeltaY = 0;
        }
        if (action == MotionEvent.ACTION_MOVE) sendCapturedMotion(event);
        if (!gameMode && desktopControls != null && !mouseInput.hasPressedButton() &&
                desktopControls.handleCapturedMouse(capturedX(), capturedY(), event)) return true;
        if (action == MotionEvent.ACTION_SCROLL) {
            addHardwareWheel(event.getAxisValue(MotionEvent.AXIS_HSCROLL), event.getAxisValue(MotionEvent.AXIS_VSCROLL));
        } else if (action == MotionEvent.ACTION_UP) {
            mouseInput.hardwareButtons(0);
            clearHardwarePress();
        } else if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS ||
                action == MotionEvent.ACTION_BUTTON_RELEASE) {
            hardwareDragDevice = device;
            updateHardwareButtons(event);
        }
        return true;
    }

    private boolean hardwareMouse(MotionEvent event) {
        lastTapTime = -1;
        if (!acceptsHardwareMouse()) return false;
        int action = event.getActionMasked();
        int device = event.getDeviceId();
        if (huaweiHonorInput && HuaweiHonorInputCompat.endsHoverPress(event)) mouseInput.hoverMiddleUp(device);
        if (trackpadScrollEndTime >= 0) {
            boolean restored = action == MotionEvent.ACTION_HOVER_MOVE && device == hardwarePointerDevice &&
                    event.getEventTime() == trackpadScrollEndTime && HuaweiHonorInputCompat.isTouchpadFinger(event) &&
                    Math.abs(event.getX() - trackpadDownX) <= 1 && Math.abs(event.getY() - trackpadDownY) <= 1;
            trackpadScrollEndTime = -1;
            if (restored) return true;
        }
        if (handleTouchpadSwipe(event)) return true;
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
            if (hardwareDragDevice == device) {
                if (action == MotionEvent.ACTION_UP) {
                    flushTrackpadMove();
                    if (trackpadPress.isPending()) pressTrackpadPrimary();
                    pointAbsoluteHardware(event);
                }
                mouseInput.hardwareButtons(0);
                clearHardwarePress();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE && hardwareDragDevice == device && event.getButtonState() == 0 &&
                (trackpadPress == TrackpadPress.PENDING || trackpadPress == TrackpadPress.DRAGGING)) {
            if (trackpadPress == TrackpadPress.PENDING && pendingTrackpadMove == null) {
                if (withinTrackpadSlop(event)) return true;
                pendingTrackpadMove = MotionEvent.obtainNoHistory(event);
                postOnAnimation(startTrackpadDrag);
                return true;
            }
            flushTrackpadMove();
            updateAbsoluteCursor(event.getX(), event.getY(), true);
            return true;
        }
        if (action == MotionEvent.ACTION_SCROLL) {
            float dx = event.getAxisValue(MotionEvent.AXIS_HSCROLL);
            float dy = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (!Float.isFinite(dx) || !Float.isFinite(dy) || (dx == 0 && dy == 0)) return true;
            if (hardwareDragDevice == device && trackpadPress != TrackpadPress.NONE &&
                    trackpadPress != TrackpadPress.WHEEL_ONLY) beginTrackpadScroll(TrackpadPress.WHEEL_ONLY);
            boolean rawTouchpad = isRawTouchpadScroll(event);
            if (!rawTouchpad && !viewport.contains(event.getX(), event.getY())) return true;
            if (hardwarePointerDevice != device) {
                if (!rawTouchpad) {
                    x = viewport.normalizedX(event.getX());
                    y = viewport.normalizedY(event.getY());
                }
                setHardwarePointerDevice(device);
            }
            addHardwareWheel(dx, dy);
            return true;
        }
        boolean inside = viewport.contains(event.getX(), event.getY());
        if (inside && (action == MotionEvent.ACTION_HOVER_ENTER || action == MotionEvent.ACTION_HOVER_MOVE)) {
            updateAbsoluteCursor(event.getX(), event.getY(), action == MotionEvent.ACTION_HOVER_MOVE);
        } else if (action == MotionEvent.ACTION_DOWN) {
            point(event);
        }
        if (huaweiHonorInput && action == MotionEvent.ACTION_HOVER_MOVE) {
            HuaweiHonorInputCompat.updateHoverButton(mouseInput, event, inside);
        }
        if (inside && (action == MotionEvent.ACTION_HOVER_ENTER || action == MotionEvent.ACTION_HOVER_MOVE ||
                action == MotionEvent.ACTION_DOWN)) {
            // 捕获会绕过 Android 的指针速度与加速曲线。即使关闭自动捕获，
            // 仍保留 Ctrl+Alt+Enter 手动切换捕获的入口。
            physicalMouse = isPhysicalMouse(event);
            if (physicalMouse && autoCaptureDesktopMouse && !mouseCaptureRequested) {
                // 让本次点击先按普通方式送达，下一次悬停再重新捕获。
                if (action == MotionEvent.ACTION_DOWN) captureOnMove = true;
                else if (captureOnMove && event.getButtonState() == 0) toggleMouseCapture();
            }
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS ||
            action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_BUTTON_RELEASE) {
            if (inside && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS)) {
                if (hardwareDragDevice != device) {
                    mouseInput.hardwareButtons(0);
                    clearHardwarePress();
                }
                hardwareDragDevice = device;
                if (action == MotionEvent.ACTION_DOWN && event.getButtonState() == 0) {
                    discardTrackpadMove();
                    trackpadDownX = event.getX();
                    trackpadDownY = event.getY();
                    trackpadPress = huaweiHonorInput && HuaweiHonorInputCompat.isTouchpadFinger(event)
                            ? TrackpadPress.FINGER_PENDING : TrackpadPress.PENDING;
                    return true;
                }
            }
            if (hardwareDragDevice == device) {
                discardTrackpadMove();
                trackpadPress = TrackpadPress.NONE;
                updateHardwareButtons(event);
            }
        }
        return true;
    }

    private void updateHardwareButtons(MotionEvent event) {
        int buttons = event.getButtonState();
        if (event.getActionMasked() == MotionEvent.ACTION_BUTTON_PRESS) {
            buttonsMissingFromState |= event.getActionButton() & ~buttons;
        } else if (event.getActionMasked() == MotionEvent.ACTION_BUTTON_RELEASE) {
            buttonsMissingFromState &= ~event.getActionButton();
            buttons &= ~event.getActionButton();
        }
        buttons |= buttonsMissingFromState;
        buttons &= MotionEvent.BUTTON_PRIMARY | MotionEvent.BUTTON_SECONDARY | MotionEvent.BUTTON_TERTIARY;
        mouseInput.hardwareButtons(buttons);
        if (buttons == 0) clearHardwarePress();
    }

    private static boolean isPen(MotionEvent event, int index) {
        if (event == null || index < 0 || index >= event.getPointerCount()) return false;
        int tool = event.getToolType(index);
        return tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER;
    }

    private void cancelPen() {
        if (penPointer < 0) return;
        if (!pendingPen.isEmpty()) clearPendingPen();
        else if (nativePenStroke) session.touch(new float[0]);
        else mouseInput.gestureLeft(false);
        penPointer = -1;
        penDevice = NO_MOUSE;
    }

    private void clearPendingPen() {
        gestureHandler.removeCallbacks(holdPen);
        pendingPen.clear();
    }

    private void startNativePen() {
        if (pendingPen.isEmpty()) return;
        if (isViewOnly() || !session.supportsNativePen()) {
            cancelPen();
            return;
        }
        viewport.recordPrimaryInput(pendingPen.get(0)[3]);
        if (remoteFocusChanged != null) remoteFocusChanged.run();
        for (float[] sample : pendingPen) session.pen(sample);
        clearPendingPen();
    }

    private void penSample(MotionEvent event, int index, int history, int phase) {
        boolean current = history < 0;
        float rawX = current ? event.getX(index) : event.getHistoricalX(index, history);
        float rawY = current ? event.getY(index) : event.getHistoricalY(index, history);
        float px = viewport.normalizedX(rawX), py = viewport.normalizedY(rawY);
        if (!nativePenStroke) {
            mouseInput.move(px, py);
            if (phase != 1) mouseInput.gestureLeft(phase == 0, phase == 2);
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
        float[] sample = {0, phase, px, py, phase == 2 ? 0 : Math.max(0, Math.min(1, pressure)),
                Math.max(-90, Math.min(90, tiltX)), Math.max(-90, Math.min(90, tiltY)), flags};
        if (phase != 0 && pendingPen.isEmpty()) {
            session.pen(sample);
            return;
        }
        long time = current ? event.getEventTime() : event.getHistoricalEventTime(history);
        if (phase == 0) {
            penDownX = rawX;
            penDownY = rawY;
            penTapDeadline = time + PEN_TAP_MS;
        }
        boolean moved = Math.hypot(rawX - penDownX, rawY - penDownY) > penTapRadius;
        if (phase == 2 && moved) {
            float[] end = pendingPen.get(pendingPen.size() - 1).clone();
            end[1] = 1;
            end[2] = px;
            end[3] = py;
            pendingPen.add(end);
        }
        pendingPen.add(sample);
        if (moved || time >= penTapDeadline || flags != 0 ||
                (event.getButtonState() & MotionEvent.BUTTON_STYLUS_SECONDARY) != 0) {
            startNativePen();
        } else if (phase == 0) {
            gestureHandler.postAtTime(holdPen, penTapDeadline);
        } else if (phase == 2) {
            float[] down = pendingPen.get(0);
            clearPendingPen();
            mouseInput.move(down[2], down[3]);
            mouseInput.click(1, 2);
        }
    }

    private boolean handlePen(MotionEvent event) {
        int action = event.getActionMasked();
        int changed = event.getActionIndex();
        if (penPointer < 0) {
            if (!isPen(event, changed)) return false;
            if ((action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_POINTER_DOWN) ||
                    isViewOnly() || pictureInPicture || gameMode ||
                    !viewport.contains(event.getX(changed), event.getY(changed))) return true;
            if (mouseStrokeActive || !contacts.isEmpty()) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            releaseMouse();
            penPointer = event.getPointerId(changed);
            penDevice = event.getDeviceId();
            setHardwarePointerDevice(penDevice);
            nativePenStroke = session.supportsNativePen();
            viewport.recordPrimaryInput(viewport.normalizedY(event.getY(changed)));
            if (remoteFocusChanged != null) remoteFocusChanged.run();
            penSample(event, changed, -1, 0);
            return true;
        }
        if (event.getDeviceId() != penDevice) return true;
        int index = event.findPointerIndex(penPointer);
        if (action == MotionEvent.ACTION_CANCEL || isViewOnly() ||
                (nativePenStroke && !session.supportsNativePen())) {
            cancelPen();
        } else if (index >= 0 && action == MotionEvent.ACTION_MOVE) {
            for (int h = 0; h < event.getHistorySize(); h++) penSample(event, index, h, 1);
            penSample(event, index, -1, 1);
        } else if (index == changed && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)) {
            if (Build.VERSION.SDK_INT >= 33 && (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0) cancelPen();
            else {
                for (int h = 0; h < event.getHistorySize(); h++) penSample(event, index, h, 1);
                penSample(event, index, -1, 2);
                penPointer = -1;
                penDevice = NO_MOUSE;
            }
        }
        return true;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (penPointer >= 0 || isPen(event, event.getActionIndex())) {
            if (!onFilterTouchEventForSecurity(event)) return false;
            if (handlePen(event)) return true;
        }
        if (isMouse(event) && !mouseStrokeActive) {
            if (onFilterTouchEventForSecurity(event) && touch(event)) return true;
        }
        return super.dispatchTouchEvent(event);
    }

    private boolean touch(MotionEvent e) {
        if (e == null || e.getPointerCount() <= 0) return false;
        // 手写笔事件由上层 dispatchTouchEvent 的 handlePen 统一处理，避免重复发送鼠标按键
        if (isPen(e, 0) && !synthesizedWheel.isReplayingTouch()) return true;
        if (isMouse(e)) return hardwareMouse(e);
        // Huawei/Honor 滚轮适配器重放的触摸本身带 huaweiHonorInput 语义标记时按手指处理；合成滚轮仅在非重放时消费。
        boolean wasReplaying = synthesizedWheel.isReplayingTouch();
        if (!wasReplaying && synthesizedWheel.onTouchEvent(e)) return true;
        boolean replayedAccessibilityTap = wasReplaying && e.getDeviceId() == 0
                && e.getToolType(0) == MotionEvent.TOOL_TYPE_UNKNOWN;

        int action = e.getActionMasked();
        if (isViewOnly() && !viewport.isZoomed() && !pointerPinned()) {
            // View-only still allows local zoom/pan, never sends mouse packets.
        }
        if (action == MotionEvent.ACTION_CANCEL ||
                (e.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER && !replayedAccessibilityTap) ||
                (action == MotionEvent.ACTION_DOWN && !viewport.contains(e.getX(), e.getY()))) {
            lastTapTime = -1;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            if (mouseCaptureRequested && !gameMode) releaseMouse();
            setHardwarePointerDevice(NO_MOUSE);
            touchRevision = mouseInput.revision();
            suppressPointerGestureFlag = mouseInput.hasVirtualButton() || !hasWindowFocus();
            if (replayedAccessibilityTap) suppressPointerGestureFlag = false;
        }
        if (!gameMode && !replayedAccessibilityTap && e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER && handleNativeTouch(e)) {
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            mouseStrokeActive = true;
            fingerDownX = e.getX();
            fingerDownY = e.getY();
            multiFinger = viewportPanActive = false;
            scroll.reset();
            twoFingerTap.begin(e.getPointerId(0), e.getX(), e.getY(), e.getEventTime());
            showCursorImmediately();
        } else if (!mouseStrokeActive) {
            return true;
        }
        if (pictureInPicture || gameMode || isViewOnly() || suppressPointerGesture()) twoFingerTap.cancel();
        updateTwoFingerTap(e);
        if (action == MotionEvent.ACTION_POINTER_DOWN && !multiFinger) {
            endFinger();
            lastTapTime = -1;
            if (dragging) {
                mouseInput.gestureLeft(false);
                dragging = mouseStrokeActive = false;
                return true;
            }
            multiFinger = true;
        }
        if (multiFinger && e.getPointerCount() >= 2 && (action == MotionEvent.ACTION_MOVE ||
                action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)) {
            if (!suppressPointerGesture()) updateMultiFingerGesture(e);
        } else if (!multiFinger) {
            if (isViewOnly()) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    viewport.finishGesture();
                    applyViewport();
                }
            } else if (replayedAccessibilityTap) {
                if (action == MotionEvent.ACTION_DOWN) {
                    pointAbsoluteHardware(e);
                } else if (action == MotionEvent.ACTION_UP) {
                    pointAbsoluteHardware(e);
                    click(1, 2);
                }
            } else {
                singleFinger(e);
            }
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            endFinger();
            if (dragging) mouseInput.gestureLeft(false);
            dragging = mouseStrokeActive = multiFinger = viewportPanActive = false;
            scroll.reset();
            scrollAccumulator.reset();
            viewport.finishGesture();
            applyViewport();
            onPointerActivityAfterStroke();
        }
        return true;
    }

    private void onPointerActivityAfterStroke() {
        if (!relative && !forceCursorVisible && !hardwareHovering) scheduleDirectCursorHide(DIRECT_CURSOR_HIDE_DELAY_MS);
    }

    private void updateTwoFingerTap(MotionEvent event) {
        int action = event.getActionMasked();
        if (!twoFingerTap.isEligible()) return;
        if (action == MotionEvent.ACTION_CANCEL || (Build.VERSION.SDK_INT >= 33 &&
                (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0)) {
            twoFingerTap.cancel();
            return;
        }
        int addedIndex = action == MotionEvent.ACTION_POINTER_DOWN ? event.getActionIndex() : -1;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (event.getToolType(i) != MotionEvent.TOOL_TYPE_FINGER ||
                    (!relativeTouch() && !viewport.contains(event.getX(i), event.getY(i)))) {
                twoFingerTap.cancel();
                return;
            }
            // 新落下的第二指尚未通过 add() 登记，仅跳过其历史采样，保留上面的 toolType 与视口校验
            if (i == addedIndex) continue;
            for (int h = 0; h < event.getHistorySize(); h++) {
                float px = event.getHistoricalX(i, h), py = event.getHistoricalY(i, h);
                if (!relativeTouch() && !viewport.contains(px, py)) {
                    twoFingerTap.cancel();
                    return;
                }
                twoFingerTap.move(event.getPointerId(i), px, py, event.getHistoricalEventTime(h));
            }
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (dragging || event.getPointerCount() != 2) {
                twoFingerTap.cancel();
                return;
            }
            int added = event.getActionIndex(), first = 1 - added;
            twoFingerTap.add(event.getPointerId(added), event.getX(added), event.getY(added),
                    event.getX(first), event.getY(first), event.getEventTime());
            if (!twoFingerTap.isEligible()) return;
            float centerX = twoFingerTap.centerX(), centerY = twoFingerTap.centerY();
            if (!relativeTouch() && !viewport.contains(centerX, centerY)) twoFingerTap.cancel();
            rightClickX = viewport.normalizedX(centerX);
            rightClickY = viewport.normalizedY(centerY);
            return;
        }
        for (int i = 0; i < event.getPointerCount(); i++) {
            twoFingerTap.move(event.getPointerId(i), event.getX(i), event.getY(i), event.getEventTime());
        }
        if (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) {
            int lifted = event.getActionIndex();
            if (twoFingerTap.lift(event.getPointerId(lifted), event.getX(lifted),
                    event.getY(lifted), event.getEventTime())) {
                setHardwarePointerDevice(NO_MOUSE);
                if (!relativeTouch()) {
                    if (virtualMouse != null) setVirtualPointer(rightClickX, rightClickY);
                    else mouseInput.move(rightClickX, rightClickY);
                }
                if (virtualMouse != null) aimMouseBar();
                fireRightClickWithFeedback();
            }
        }
    }

    private void endFinger() {
        gestureHandler.removeCallbacks(holdFinger);
        if (fingerDown != null) fingerDown.recycle();
        fingerDown = null;
    }

    private boolean dragging;

    private void beginHeldDrag() {
        if (fingerDown == null || multiFinger || fingerMoved || suppressPointerGesture() ||
                pictureInPicture || isViewOnly() || !containsWithEdgeTolerance(fingerDownX, fingerDownY)) return;
        twoFingerTap.cancel();
        if (!relativeTouch()) updateAbsoluteCursor(fingerDownX, fingerDownY, false);
        mouseInput.gestureLeft(true);
        dragging = true;
        lastTapTime = -1;
        pulseCursor();
    }

    private void singleFinger(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            endFinger();
            fingerMoved = false;
            injectedMouseStroke = synthesizedWheel.isReplayingTouch();
            lastX = fingerDownX;
            lastY = fingerDownY;
            smoothedSpeedDpPerMs = 0f;
            if (!relativeTouch() && !mouseInput.hasVirtualButton() && !viewport.contains(lastX, lastY)) return;
            fingerDown = MotionEvent.obtain(event);
            lastFingerMoveMs = event.getEventTime();
            if (!suppressPointerGesture() && !gameMode && !pictureInPicture) {
                gestureHandler.postDelayed(holdFinger, 430L);
            }
            return;
        }
        if (fingerDown == null || action == MotionEvent.ACTION_CANCEL ||
                (Build.VERSION.SDK_INT >= 33 && (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0)) return;
        for (int h = 0; h < event.getHistorySize(); h++) {
            fingerSample(event, MotionEvent.ACTION_MOVE, event.getHistoricalX(h), event.getHistoricalY(h),
                    event.getHistoricalEventTime(h));
        }
        fingerSample(event, action, event.getX(), event.getY(), event.getEventTime());
        if (!dragging && !fingerMoved && !mouseInput.hasVirtualButton() &&
                action == MotionEvent.ACTION_UP && !suppressPointerGesture() &&
                containsWithEdgeTolerance(fingerDownX, fingerDownY)) {
            point(event);
            cursor.performClick();
            lastTapTime = event.getEventTime();
            lastTapX = x;
            lastTapY = y;
        }
    }

    private void fingerSample(MotionEvent event, int action, float px, float py, long sampleTimeMs) {
        if (!fingerMoved && Math.hypot(px - fingerDownX, py - fingerDownY) > fingerTapRadius) {
            fingerMoved = true;
            gestureHandler.removeCallbacks(holdFinger);
            twoFingerTap.cancel();
            lastTapTime = -1;
            if (injectedMouseStroke && !dragging && !relativeTouch() && !suppressPointerGesture()
                    && viewport.contains(fingerDownX, fingerDownY)) {
                updateAbsoluteCursor(fingerDownX, fingerDownY, false);
                mouseInput.gestureLeft(true);
                dragging = true;
            }
        }
        if ((dragging || fingerMoved || mouseInput.hasVirtualButton()) && (px != lastX || py != lastY)) {
            float stepDx = px - lastX, stepDy = py - lastY;
            long sampleDt = Math.max(1L, sampleTimeMs - lastFingerMoveMs);
            lastFingerMoveMs = sampleTimeMs;
            if (relativeTouch()) {
                // 个人定制：相对触控带阻尼与加速曲线移动光标，保留边缘自动平移与边缘滑动，并更新基准坐标
                moveDirectBallistic(stepDx, stepDy, sampleDt, true);
                lastX = px;
                lastY = py;
            } else {
                if (dragging || mouseInput.hasVirtualButton()) {
                    updateAbsoluteCursor(px, py, true);
                }
                lastX = px;
                lastY = py;
            }
            updateSurfaceEdgeGlide(px, py);
        } else if (px != lastX || py != lastY) {
            lastX = px;
            lastY = py;
            lastFingerMoveMs = sampleTimeMs;
        }
    }
    private long lastFingerMoveMs;

    private void updateMultiFingerGesture(MotionEvent event) {
        int action = event.getActionMasked();
        int lifted = action == MotionEvent.ACTION_POINTER_UP ? event.getActionIndex() : -1;
        int count = event.getPointerCount() - (lifted >= 0 ? 1 : 0);
        float focusX = 0, focusY = 0;
        int first = -1, second = -1;
        if (count < 2) {
            scroll.reset();
            viewport.finishGesture();
            applyViewport();
            return;
        }
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (i == lifted) continue;
            focusX += event.getX(i);
            focusY += event.getY(i);
            if (first < 0) first = i;
            else if (second < 0) second = i;
        }
        if (first < 0 || second < 0) {
            scroll.reset();
            viewport.finishGesture();
            applyViewport();
            return;
        }
        focusX /= count;
        focusY /= count;
        if (event.getPointerId(first) > event.getPointerId(second)) {
            int swap = first;
            first = second;
            second = swap;
        }
        float x0 = event.getX(first), y0 = event.getY(first);
        float x1 = event.getX(second), y1 = event.getY(second);
        float span = count == 2 ? Math.max(1f, (float) Math.hypot(x1 - x0, y1 - y0)) : 1f;
        if (action == MotionEvent.ACTION_MOVE && viewport.width() > 0) {
            moveMultiFingerGesture(twoFingerGesture.update(x0, y0, x1, y1), focusX, focusY, span);
        } else {
            twoFingerGesture.begin(count, x0, y0, x1, y1);
            pinchSpan = span;
            viewportPanActive = false;
            scroll.reset();
            gestureX = focusX;
            gestureY = focusY;
        }
    }

    private float pinchSpan;

    private void moveMultiFingerGesture(TwoFingerGesture.Mode mode, float focusX, float focusY, float span) {
        if (mode == TwoFingerGesture.Mode.UNDECIDED) return;
        twoFingerTap.cancel();
        if (isViewOnly()) {
            // View-only supports local pan/zoom only.
            float moveX = focusX - gestureX, moveY = focusY - gestureY;
            gestureX = focusX;
            gestureY = focusY;
            if (mode == TwoFingerGesture.Mode.PINCH && span > 0 && pinchSpan > 0) {
                viewport.zoomBy(span / pinchSpan, focusX, focusY, moveX, moveY);
                pinchSpan = span;
            } else if (viewport.isZoomed()) {
                viewport.panBy(moveX, moveY);
            }
            applyViewport();
            return;
        }

        float previousFocalX = gestureX, previousFocalY = gestureY;
        float moveX = focusX - gestureX, moveY = focusY - gestureY;
        gestureX = focusX;
        gestureY = focusY;
        boolean inside = viewport.contains(focusX, focusY);

        if (mode == TwoFingerGesture.Mode.SCROLL) {
            if (inside) {
                // 个人定制：自然滚动开关控制滚轮方向，单轴锁定与余量保留保证滚轮一格不丢、转向不乱
                int vTicks = scrollAccumulator.consume(moveY, scrollStepPx, naturalScroll);
                int hTicks = gestureHAcc.consume(-moveX, scrollStepPx, false);
                // 单轴优先：本帧纵轴出格时不额外混入横轴，避免斜向抖动一次出双轴
                if (vTicks != 0) hTicks = 0;
                else if (hTicks != 0) scrollAccumulator.reset();
                int vSteps = applyWheelInversion(vTicks);
                int hSteps = applyWheelInversion(hTicks);
                boolean useBar = virtualMouse != null && !Float.isNaN(virtualX) && !Float.isNaN(virtualY);
                float wx = useBar ? virtualX : (relativeTouch() ? x : viewport.normalizedX(fingerDownX));
                float wy = useBar ? virtualY : (relativeTouch() ? y : viewport.normalizedY(fingerDownY));
                if (vSteps != 0) mouseInput.wheelAt(wx, wy, 0, vSteps, session.wheelBackend());
                else if (hSteps != 0) mouseInput.wheelAt(wx, wy, hSteps, 0, session.wheelBackend());
            }
            return;
        }
        scrollAccumulator.reset();
        gestureHAcc.reset();

        if (mode == TwoFingerGesture.Mode.PAN && (!viewport.canManuallyPan() ||
                (viewport.isZoomed() && !viewportPanActive && !inside))) return;
        float tipX = viewport.left() + virtualX * viewport.width();
        float tipY = viewport.top() + virtualY * viewport.height();
        if (mode == TwoFingerGesture.Mode.PINCH) {
            if (pinchSpan > 0) viewport.zoomBy(span / pinchSpan, previousFocalX, previousFocalY, moveX, moveY);
            pinchSpan = span;
        } else {
            viewportPanActive = true;
            viewport.panBy(moveX, moveY);
        }
        if (virtualMouse != null && mouseBarMode != VirtualMousePreference.Mode.PINNED && viewport.width() > 0) {
            virtualX = viewport.normalizedX(tipX);
            virtualY = viewport.normalizedY(tipY);
        }
        applyViewport();
    }

    private boolean naturalScroll = true;
    private PointerBallistics.ScrollAccumulator gestureHAcc = new PointerBallistics.ScrollAccumulator();

    @Override public boolean performClick() { super.performClick(); return true; }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        activeSurface = holder.getSurface();
        applySurfaceFrameRate(activeSurface);
        session.surface(activeSurface);
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        activeSurface = holder.getSurface();
        applySurfaceFrameRate(activeSurface);
    }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        activeSurface = null;
        releaseMouse();
        session.surface(null);
    }

    @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) {
            if (mouseCaptureRequested) releaseMouse();
            mouseInput.releaseHoverMiddleButtons();
            hardwarePointerPositioned = false;
            synthesizedWheel.reset();
            synthesizedWheelInside = false;
            cursor.updateHardwareIcon();
        }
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
        private final Drawable glyph;
        private final int glyphSize;
        private final android.util.SparseArray<PointerIcon> icons = new android.util.SparseArray<>();
        private int shape;
        private RemoteCursorBitmap bitmap;
        private int hostDisplay = -1;
        private float hostX, hostY;

        Cursor(Context context) {
            super(context);
            setClickable(true);
            setDefaultFocusHighlightEnabled(false);
            glyph = context.getDrawable(R.drawable.remote_cursor_shapes).mutate();
            glyphSize = Math.round(15 * density * 48 / 21.5f);
        }

        void setAppearance(int value, RemoteCursorBitmap image) {
            if (shape == value && bitmap == image) return;
            shape = value;
            bitmap = image;
            glyph.setLevel(shape);
            updateHardwareIcon();
            invalidate();
        }

        void updateHardwareIcon() {
            if (hardwarePointerDevice == NO_MOUSE || isViewOnly()) {
                setPointerIcon(null);
                return;
            }
            setPointerIcon(remotePointerIcon());
        }

        private PointerIcon remotePointerIcon() {
            if (shape == 1) {
                return PointerIcon.getSystemIcon(getContext(), PointerIcon.TYPE_NULL);
            }
            if (bitmap != null) {
                try {
                    PointerIcon custom = bitmap.pointerIcon(density);
                    if (custom != null) return custom;
                } catch (RuntimeException ignored) { }
                return PointerIcon.getSystemIcon(getContext(), PointerIcon.TYPE_ARROW);
            }
            PointerIcon icon = icons.get(shape);
            if (icon != null) return icon;
            try {
                Bitmap pixels = Bitmap.createBitmap(glyphSize, glyphSize, Bitmap.Config.ARGB_8888);
                glyph.setBounds(0, 0, glyphSize, glyphSize);
                glyph.draw(new Canvas(pixels));
                icon = PointerIcon.create(pixels, glyphSize / 2f, glyphSize / 2f);
            } catch (RuntimeException ignored) {
                icon = null;
            }
            if (icon == null) return PointerIcon.getSystemIcon(getContext(), PointerIcon.TYPE_ARROW);
            icons.put(shape, icon);
            return icon;
        }

        @Override public PointerIcon onResolvePointerIcon(MotionEvent event, int index) {
            if (event == null || index < 0 || index >= event.getPointerCount()) {
                return PointerIcon.getSystemIcon(getContext(), PointerIcon.TYPE_ARROW);
            }
            boolean mouse = isMouse(event);
            if (!viewport.contains(event.getX(index), event.getY(index)) || (mouse && !acceptsHardwareMouse())) {
                return PointerIcon.getSystemIcon(getContext(), PointerIcon.TYPE_ARROW);
            }
            return mouse ? remotePointerIcon() : super.onResolvePointerIcon(event, index);
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent event) { return touch(event); }

        @Override public boolean performClick() {
            if (isViewOnly()) return false;
            super.performClick();
            if (virtualMouse != null && !Float.isNaN(virtualX)) {
                aimMouseBar();
            }
            click(1, 2);
            return true;
        }

        @Override protected void onDraw(Canvas canvas) {
            if (isViewOnly() || viewport.width() <= 0 || viewport.height() <= 0) return;
            if (shape == 1) return;
            if (desktopMouseCaptured()) {
                drawPointerGlyphOrBitmap(canvas, capturedX(), capturedY(), 1f);
                return;
            }
            if (hardwarePointerDevice != NO_MOUSE && hardwareHovering) return;
            float tipX = cursorScreenX();
            float tipY = cursorScreenY();
            float alpha = (relative || forceCursorVisible || hardwareHovering) ? 1f : cursorAlpha;
            if (alpha <= 0.01f) return;

            // If remote cursor bitmap is available, draw it; otherwise draw our crisp personal custom arrow.
            if (bitmap != null) {
                drawPointerGlyphOrBitmap(canvas, tipX, tipY, alpha);
                return;
            }
            boolean buttonActive = dragging || mouseInput.hasAnyButton() || SystemClock.uptimeMillis() < clickPulseUntilMs;
            int alphaInt = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
            boolean nearHiddenEdge = tipX > getWidth() - 8f * density || tipY > getHeight() - 8f * density;
            android.content.res.Configuration config = getResources().getConfiguration();
            float shortSideDp = config.screenWidthDp > 0 && config.screenHeightDp > 0
                    ? Math.min(config.screenWidthDp, config.screenHeightDp)
                    : Math.min(getResources().getDisplayMetrics().widthPixels, getResources().getDisplayMetrics().heightPixels)
                            / Math.max(1f, density);
            float cursorScale = shortSideDp < 540f ? 0.64f : 0.76f;
            Paint paint = cursorPaint;
            int saved = canvas.save();
            canvas.translate(tipX, tipY);
            canvas.scale(density * cursorScale, density * cursorScale);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);

            if (buttonActive) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.argb(Math.round(alpha * 54f), 0x3B, 0x82, 0xF6));
                canvas.drawCircle(0f, 0f, 9.5f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.5f);
                paint.setColor(Color.argb(Math.round(alpha * 195f), 0x60, 0xA5, 0xFA));
                canvas.drawCircle(0f, 0f, 9.5f, paint);
            } else if (nearHiddenEdge) {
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

            int shadowSave = canvas.save();
            canvas.translate(0.75f, 1.25f);
            paint.setStyle(Paint.Style.FILL_AND_STROKE);
            paint.setStrokeWidth(1.8f);
            paint.setColor(Color.argb(Math.round(alpha * 92f), 0, 0, 0));
            canvas.drawPath(arrowPath(), paint);
            canvas.restoreToCount(shadowSave);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.75f);
            paint.setColor(Color.argb(alphaInt, 0x14, 0x16, 0x1B));
            canvas.drawPath(arrowPath(), paint);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(buttonActive ? Color.argb(alphaInt, 0xEA, 0xF2, 0xFF) : Color.argb(alphaInt, 0xFF, 0xFF, 0xFF));
            canvas.drawPath(arrowPath(), paint);
            canvas.restoreToCount(saved);
        }

        private Path arrow;

        private Path arrowPath() {
            if (arrow == null) {
                arrow = new Path();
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
            return arrow;
        }

        private void drawPointerGlyphOrBitmap(Canvas canvas, float px, float py, float alpha) {
            if (bitmap != null) {
                bitmap.draw(canvas, px, py, density);
                return;
            }
            glyph.setLevel(shape);
            glyph.setAlpha(Math.round(alpha * 255f));
            int saved = canvas.save();
            canvas.translate(px - glyphSize / 2f, py - glyphSize / 2f);
            glyph.setBounds(0, 0, glyphSize, glyphSize);
            glyph.draw(canvas);
            canvas.restoreToCount(saved);
        }
    }
}
