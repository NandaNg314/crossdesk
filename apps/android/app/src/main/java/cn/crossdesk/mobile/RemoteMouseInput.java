package cn.crossdesk.mobile;

import android.view.InputDevice;
import android.view.KeyEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Shared button ownership (left, right, middle) and cursor position for the video surface and floating controls. */
final class RemoteMouseInput {
    static final int BUTTON_LEFT = 0;
    static final int BUTTON_RIGHT = 1;
    static final int BUTTON_MIDDLE = 2;

    interface Sender { void send(float x, float y, int flag, int wheel, boolean clickRelease); }
    interface RelativeMotion { void move(float dx, float dy, long dtMs); }
    interface DirectPixelMotion { void movePixels(float dxPx, float dyPx, long dtMs); }
    private static final int SCAN_BTN_RIGHT = 0x111; // Linux BTN_RIGHT
    RelativeMotion relativeMotion;
    DirectPixelMotion directPixelMotion;
    Runnable buttonStateChanged;
    private final Sender sender;
    private float x = .5f, y = .5f;
    private boolean gestureLeft;
    private final int[] virtualButtonCounts = new int[3];
    private int hardwareButtons;
    private final Set<Integer> backButtonDevices = new HashSet<>();
    // Remember where each hover press began, including presses that started in a black margin.
    private final Map<Integer, Boolean> hoverMiddleDevices = new HashMap<>();
    private long revision;
    Runnable didCancel, aimVirtualPointer;
    private final List<Runnable> cancelListeners = new ArrayList<>();
    float viewportWidth, viewportHeight;

    RemoteMouseInput(Sender sender) { this.sender = sender; }
    RemoteMouseInput(SampleSender sender) {
        this.sender = (x, y, flag, wheel, clickRelease) -> sender.send(x, y, flag, wheel);
    }
    interface SampleSender { void send(float x, float y, int flag, int wheel); }
    void addCancelListener(Runnable listener) {
        if (listener != null && !cancelListeners.contains(listener)) cancelListeners.add(listener);
    }

    float x() { return x; }
    float y() { return y; }
    boolean hasVirtualButton() {
        return virtualButtonCounts[BUTTON_LEFT] > 0 || virtualButtonCounts[BUTTON_RIGHT] > 0
                || virtualButtonCounts[BUTTON_MIDDLE] > 0;
    }
    boolean hasAnyButton() { return gestureLeft || hasVirtualButton(); }
    boolean hasPressedButton() { return buttons() != 0; }
    long revision() { return revision; }
    private int buttons() {
        return hardwareButtons | (gestureLeft || virtualButtonCounts[BUTTON_LEFT] > 0 ? 1 : 0)
                | (virtualButtonCounts[BUTTON_RIGHT] > 0 || !backButtonDevices.isEmpty() ? 2 : 0)
                | (virtualButtonCounts[BUTTON_MIDDLE] > 0 || hoverMiddleDevices.containsValue(true) ? 4 : 0);
    }
    static boolean isRightButtonBack(KeyEvent event, boolean mouseBackAsRightClick) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_BACK) return false;
        int scanCode = event.getScanCode();
        if (scanCode == SCAN_BTN_RIGHT) return true;
        // Only Android TV firmware drops scan codes; keep phone/tablet Back navigation intact.
        return mouseBackAsRightClick && scanCode == 0 && event.isFromSource(InputDevice.SOURCE_MOUSE)
                && isAndroidTv(event);
    }
    private static boolean isAndroidTv(KeyEvent event) {
        android.content.Context ctx = null;
        try {
            java.lang.reflect.Method m = Class.forName("android.app.ActivityThread").getMethod("currentApplication");
            ctx = (android.content.Context) m.invoke(null);
        } catch (Exception ignored) { }
        android.content.res.Configuration config = ctx != null
                ? ctx.getResources().getConfiguration()
                : android.content.res.Resources.getSystem().getConfiguration();
        return (config.uiMode & android.content.res.Configuration.UI_MODE_TYPE_MASK)
                == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION;
    }
    void backButtonDown(int device, int repeat) {
        if (repeat != 0) return;
        int previous = buttons();
        backButtonDevices.add(device);
        sendChanges(previous);
        notifyButtonStateChanged();
    }
    boolean backButtonUp(int device) {
        int previous = buttons();
        if (!backButtonDevices.remove(device)) return false;
        sendChanges(previous);
        notifyButtonStateChanged();
        return true;
    }
    void hoverMiddleDown(int device, boolean inside) {
        int previous = buttons();
        if (hoverMiddleDevices.putIfAbsent(device, inside) == null) sendChanges(previous);
    }
    void hoverMiddleUp(int device) {
        if (hoverMiddleDevices.isEmpty()) return;
        int previous = buttons();
        if (hoverMiddleDevices.remove(device) != null) sendChanges(previous);
    }
    void releaseHoverMiddleButtons() {
        int previous = buttons();
        hoverMiddleDevices.clear();
        sendChanges(previous);
    }
    private void sendChanges(int previous) { sendChanges(previous, false); }
    private void sendChanges(int previous, boolean clickRelease) {
        int current = buttons();
        for (int i = 0; i < 3; i++) {
            int bit = 1 << i;
            if (((previous ^ current) & bit) != 0) {
                int flag = 2 * i + ((current & bit) != 0 ? 1 : 2);
                sender.send(x, y, flag, 0, clickRelease && flag == 2);
            }
        }
    }
    void hardwareButtons(int mask) {
        int previous = buttons();
        hardwareButtons = mask & 7;
        sendChanges(previous);
        notifyButtonStateChanged();
    }
    void setPosition(float x, float y) {
        if (!Float.isFinite(x) || !Float.isFinite(y)) return;
        this.x = Math.max(0, Math.min(1, x));
        this.y = Math.max(0, Math.min(1, y));
    }
    void move(float x, float y) {
        setPosition(x, y);
        send(0, 0);
    }

    /**
     * Finger-locked movement for the coupled VirtualMouseBar with gentle flick assist so the mouse
     * stays glued under the user's thumb at normal speed and smoothly crosses wide tablets on flicks.
     */
    void virtualMouseMove(float dx, float dy, long dtMs) {
        if (!Float.isFinite(dx) || !Float.isFinite(dy) || (dx == 0f && dy == 0f)) return;
        if (viewportWidth <= 0 || viewportHeight <= 0) return;
        if (directPixelMotion != null) {
            directPixelMotion.movePixels(dx, dy, dtMs);
        } else if (relativeMotion != null) {
            relativeMotion.move(dx, dy, dtMs);
        } else {
            move(x + dx / viewportWidth, y + dy / viewportHeight);
        }
    }
    /** Finger-locked drag when holding Left/Right plate directly on VirtualMouseBar. */
    void virtualMouseDrag(float dx, float dy) {
        virtualMouseDrag(dx, dy, (long) PointerBallistics.FALLBACK_DT_MS);
    }

    void virtualMouseDrag(float dx, float dy, long dtMs) {
        if (!hasVirtualButton() || viewportWidth <= 0 || viewportHeight <= 0) return;
        if (!Float.isFinite(dx) || !Float.isFinite(dy) || (dx == 0f && dy == 0f)) return;
        if (directPixelMotion != null) {
            directPixelMotion.movePixels(dx, dy, dtMs);
        } else if (relativeMotion != null) {
            relativeMotion.move(dx, dy, dtMs);
        } else {
            move(x + dx / viewportWidth, y + dy / viewportHeight);
        }
    }

    void drag(float dx, float dy) {
        drag(dx, dy, (long) PointerBallistics.FALLBACK_DT_MS);
    }

    void drag(float dx, float dy, long dtMs) {
        if (!hasVirtualButton() || viewportWidth <= 0 || viewportHeight <= 0) return;
        if (!Float.isFinite(dx) || !Float.isFinite(dy) || (dx == 0f && dy == 0f)) return;
        if (relativeMotion != null) {
            relativeMotion.move(dx, dy, dtMs);
        } else {
            move(x + dx / viewportWidth, y + dy / viewportHeight);
        }
    }

    void gestureLeft(boolean down) { gestureLeft(down, false); }
    void gestureLeft(boolean down, boolean clickRelease) {
        if (down && hasVirtualButton()) return;
        if (gestureLeft == down) return;
        int previous = buttons();
        gestureLeft = down;
        sendChanges(previous, clickRelease);
        notifyButtonStateChanged();
    }

    void click(int down, int up) {
        if (hasVirtualButton() || (buttons() & (1 << ((down - 1) / 2))) != 0) return;
        send(down, 0);
        sender.send(x, y, up, 0, up == 2);
    }
    void virtualButton(boolean left, boolean down) {
        virtualButton(left ? BUTTON_LEFT : BUTTON_RIGHT, down);
    }

    void virtualMiddle(boolean down) {
        virtualButton(BUTTON_MIDDLE, down);
    }

    void virtualButton(int button, boolean down) {
        if (button < BUTTON_LEFT || button > BUTTON_MIDDLE) return;
        int previousCount = virtualButtonCounts[button];
        if (!down && previousCount == 0) return;
        boolean stateChanged = down ? previousCount == 0 : previousCount == 1;
        int previous = buttons();
        virtualButtonCounts[button] = down ? previousCount + 1 : previousCount - 1;
        if (!stateChanged) return;
        if (aimVirtualPointer != null) aimVirtualPointer.run();
        revision++;
        sendChanges(previous);
        notifyButtonStateChanged();
    }

    void scroll(int direction) {
        if (direction == 0) return;
        if (aimVirtualPointer != null) aimVirtualPointer.run();
        send(7, direction > 0 ? 1 : -1);
    }
    void wheel(int dx, int dy) {
        if (dx != 0) send(8, dx);
        if (dy != 0) send(7, dy);
    }
    enum WheelBackend {
        DEFAULT, X11, WAYLAND;

        // The Wayland portal's positive vertical axis scrolls down.
        int verticalSteps(int dy) { return this == WAYLAND ? -dy : dy; }
    }

    void wheelAt(float x, float y, int dx, int dy, WheelBackend backend) {
        if (dx == 0 && dy == 0) return;
        if (!Float.isFinite(x) || !Float.isFinite(y)) return;
        if (backend == WheelBackend.DEFAULT) {
            this.x = x;
            this.y = y;
        } else {
            // Linux injects the wheel at the system cursor. Both packets use the ordered mouse stream.
            move(x, y);
        }
        wheel(dx, dy, backend);
    }
    void wheel(int dx, int dy, WheelBackend backend) {
        // X11 button 6 scrolls left.
        wheel(backend == WheelBackend.X11 ? -dx : dx, backend.verticalSteps(dy));
    }
    void releaseAll() {
        int previous = buttons();
        backButtonDevices.clear();
        hoverMiddleDevices.clear();
        hardwareButtons = 0;
        gestureLeft = false;
        java.util.Arrays.fill(virtualButtonCounts, 0);
        sendChanges(previous);
        revision++;
        if (didCancel != null) didCancel.run();
        for (Runnable listener : cancelListeners) listener.run();
        notifyButtonStateChanged();
    }
    private void notifyButtonStateChanged() {
        if (buttonStateChanged != null) buttonStateChanged.run();
    }

    private void send(int flag, int wheel) { sender.send(x, y, flag, wheel, false); }
}
