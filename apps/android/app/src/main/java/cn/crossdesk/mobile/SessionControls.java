package cn.crossdesk.mobile;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.View.OnGenericMotionListener;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import cn.crossdesk.mobile.VirtualMousePreference.Mode;

/**
 * Safe-area session chrome:
 * - Edge Quick-Action Dock (snaps to right or left edge, vertically draggable, collapsible)
 * - Slide-out Side Control Drawer
 * - 3-tab Docked RemoteKeyboard
 * - Full-screen FloatingKeymapEditor host
 */
@SuppressLint("ViewConstructor")
final class SessionControls extends FrameLayout implements RemoteVideoView.DesktopMouseControls {
    interface Actions {
        void disconnect();
        // 抽屉底部的危险按钮确认后直接断开，不再经过 Activity 的二次确认框。
        default void disconnectNow() { disconnect(); }
        default boolean supportsDisconnectLock() { return false; }
        default void disconnectLocked() { }
        void display();
        void clipboard();
        default void pasteClipboardOneTap() { }
        default void uploadKeymapToComputer() { }
        default void fetchKeymapFromComputer() { }
        void key(int code);
        default void keyHold(int code, boolean down) {
            if (down) key(code);
        }
        void chord(int code, int[] modifiers);
        default void shortcut(int code) { chord(code, new int[]{0x11}); }
        default void lockWorkstation() { }
        default void showDesktop() { }
        default void showAllWindows() { }
        default void cycleOrientation() { }
        default String orientationLabel() { return L10n.tr("自动"); }
        default boolean isOrientationLocked() { return false; }
        default void toggleViewOnly() { }
        default boolean isViewOnly() { return false; }
        default void setRelativeMouse(boolean relative) { }
        default void onMousePreferencesChanged() { }
        void text(String value);
        void mute();
        void mouse();
        default void virtualMouse() { }
        default boolean autoRotate() { return true; }
        default void setAutoRotate(boolean enabled) { }
        default boolean layoutTextEnabled() { return false; }
        default boolean textEdit(int deletions, String value) { return false; }
        default boolean pasteText(String text) { return textEdit(0, text); }
        void videoSettings(int field, int value);
        default void retryVideoSettings() { }
        default void setVideoFillScreen(boolean fill) { }
        default void displayResolution(RemoteDisplayResolutions.Mode mode) { }
        void sendFile();
        void saveFile(java.io.File file);
        void secureAttention();
        default void releasePhysicalKeys() { }
        default void toggleMicrophone() { }
        default void togglePrivacy() { }
        default void keyboardMapping() { }
        default boolean preImeKey(KeyEvent event) { return false; }
        // 按键方案同步进行中时，抽屉内的上传/拉取按钮需要置灰防重入。
        default boolean keymapSyncBusy() { return false; }
    }

    static final String SWAP_MAC_CTRL_CMD_KEY = "swapMacCtrlCmd";
    static final String AUTO_KEYBOARD = "autoKeyboard";

    // 会话内浮层统一深色玻璃视觉 Token（Apple HIG / Linear 深色规范）
    static final int GLASS_SURFACE_92 = 0xEB121215;
    static final int GLASS_SURFACE_88 = 0xE0121215;
    static final int GLASS_SURFACE_COLLAPSED = 0xCC121215;
    static final int GLASS_CARD = 0xFF1A1A1F;
    static final int GLASS_CARD_ALT = 0xFF202026;
    static final int GLASS_CONTROL = 0xFF25252C;
    static final int GLASS_CONTROL_PRESSED = 0xFF32323B;
    static final int GLASS_GROOVE = 0x10FFFFFF;
    static final int GLASS_SEGMENT_ACTIVE = 0xFF2C2C33;
    static final int GLASS_HAIRLINE = 0x12FFFFFF;
    static final int GLASS_HAIRLINE_STRONG = 0x24FFFFFF;
    static final int GLASS_TEXT_PRIMARY = 0xFFEDEDEF;
    static final int GLASS_TEXT_SECONDARY = 0xFF9A9AA2;
    static final int GLASS_ICON_MUTED = 0xFFB8B8C0;
    static final int GLASS_ACCENT = 0xFF0A84FF;
    static final int GLASS_ACCENT_SOFT = 0x220A84FF;
    static final int GLASS_ACCENT_STROKE = 0x550A84FF;
    static final int GLASS_GREEN = 0xFF30D158;
    static final int GLASS_ORANGE = 0xFFFF9F0A;
    static final int GLASS_RED = 0xFFFF453A;
    static final int GLASS_RED_SOFT = 0x1FFF453A;
    static final int GLASS_RED_STROKE = 0x40FF453A;
    static final PathInterpolator MOTION_CURVE = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    static final long PRESS_DURATION_MS = 150L;
    static final float PRESS_SCALE = 0.98f;

    static void clipRounded(View view, float radiusPx) {
        MobileUi.clipRounded(view, radiusPx);
    }

    static GradientDrawable glassShape(MobileUi ui, int fill, int stroke, int radiusDp) {
        GradientDrawable shape = ui.background(fill, radiusDp);
        if (stroke != Color.TRANSPARENT) {
            shape.setStroke(Math.max(1, ui.dp(0.75f)), stroke);
        }
        return shape;
    }

    static GradientDrawable glassShape(float density, int fill, int stroke, float radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(radiusDp * density);
        if (stroke != Color.TRANSPARENT) {
            shape.setStroke(Math.max(1, Math.round(0.75f * density)), stroke);
        }
        return shape;
    }

    static void animatePressScale(View view, boolean pressed) {
        float target = pressed ? PRESS_SCALE : 1f;
        view.animate()
                .scaleX(target)
                .scaleY(target)
                .setDuration(PRESS_DURATION_MS)
                .setInterpolator(MOTION_CURVE)
                .start();
    }

    @SuppressLint("ClickableViewAccessibility")
    static void bindPressScale(View view) {
        view.setOnTouchListener((v, event) -> {
            if (!v.isEnabled() || !v.isClickable()) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                animatePressScale(v, true);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                animatePressScale(v, false);
            }
            return false;
        });
    }

    private boolean macHost, knownHost;

    private final MobileUi ui;
    private final FloatingKeymapStore keymapStore;
    private final Actions actions;
    private final Runnable keymapUpdated;
    private final SharedPreferences dockPrefs;
    private final SharedPreferences settingsPrefs;
    private SharedPreferences inputDefaults;

    private final LinearLayout waiting;
    private final LinearLayout edgeDock;
    private final FrameLayout dockCollapseBtn;
    private final MobileUi.Icon dockCollapseIcon;
    private final LinearLayout dockButtonsBox;

    private View drawerScrim;
    private final SideControlDrawer drawer;
    private boolean drawerOpen;
    private boolean drawerClosing;

    private FrameLayout keymapEditorHost;
    private FloatingKeymapEditor keymapEditor;
    private View filePanelScrim;
    private LinearLayout filePanel;
    private String filePanelPage = "files";

    private SessionFileList fileList;
    private RemoteFileList remoteList;

    private final RemoteKeyboard keyboard;
    private final IntConsumer keyboardInsetChanged;
    private int safeLeftPx, safeRightPx;
    private java.util.function.Consumer<Boolean> expandedMouseVisibilityListener;
    private VirtualMouseBar mouseBar;
    private float collapsedMouseX = Float.NaN, collapsedMouseY = Float.NaN;
    private float collapsedNormX = Float.NaN, collapsedNormY = Float.NaN;
    private float lastCursorX = Float.NaN, lastCursorY = Float.NaN;
    private boolean relativeMode = true;
    private boolean mouseVisible = true, pictureInPicture, viewOnly;
    private boolean lastNotifiedExpandedMouseVisible;
    private String hostPlatform = "windows";
    private TextView viewOnlyNotice;
    private NativeSession gameSession;
    private RemoteVideoView gameVideo;
    private GamePadView gamePad;
    private boolean gameActive;
    private boolean gameMouseVisible;

    boolean gameModeActive() { return gameActive; }

    void refreshMicrophone() {
        drawer.refreshState();
    }

    void refreshSessionControls() {
        drawer.refreshState();
    }

    private boolean dockRight = true;
    private boolean dockCollapsed = false;
    private float dockNormY = 0.28f;
    private final List<SessionCutout> cutouts = new ArrayList<>();

    private final ViewTreeObserver.OnGlobalLayoutListener legacyKeyboardLayout = this::legacyKeyboardLayout;
    private final Rect desktopBounds = new Rect();
    private RemoteVideoSettings settings = new RemoteVideoSettings(1);

    private void legacyKeyboardLayout() {
        if (android.os.Build.VERSION.SDK_INT >= 30) return;
        android.graphics.Rect visible = new android.graphics.Rect();
        getWindowVisibleDisplayFrame(visible);
        int height = Math.max(0, getRootView().getHeight() - visible.bottom);
        keyboardInsets(height, height > ui.dp(80), 0);
    }

    SessionControls(Context context, MobileUi ui, FloatingKeymapStore keymapStore,
                    IntConsumer keyboardInsetChanged, Runnable keymapUpdated, Actions actions) {
        super(context);
        this.ui = ui;
        this.keymapStore = keymapStore;
        this.keyboardInsetChanged = keyboardInsetChanged;
        this.keymapUpdated = keymapUpdated;
        this.actions = actions;
        setMotionEventSplittingEnabled(true);
        setClipChildren(false);
        setClipToPadding(false);

        dockPrefs = context.getSharedPreferences("session_dock_v1", Context.MODE_PRIVATE);
        settingsPrefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        inputDefaults = settingsPrefs;
        dockRight = dockPrefs.getBoolean("dockRight", true);
        dockCollapsed = dockPrefs.getBoolean("dockCollapsed", false);
        dockNormY = Math.max(0.08f, Math.min(0.88f, dockPrefs.getFloat("dockNormY", 0.28f)));
        relativeMode = settingsPrefs.getBoolean(PointerBallistics.KEY_RELATIVE_MOUSE, true);
        mouseVisible = PointerBallistics.loadVirtualMouseVisible(settingsPrefs, relativeMode);
        if (settingsPrefs.contains(PointerBallistics.KEY_VIRTUAL_MOUSE_NORM_X)
                && settingsPrefs.contains(PointerBallistics.KEY_VIRTUAL_MOUSE_NORM_Y)) {
            collapsedNormX = bound(settingsPrefs.getFloat(PointerBallistics.KEY_VIRTUAL_MOUSE_NORM_X, 0.90f), 0.03f, 0.97f);
            collapsedNormY = bound(settingsPrefs.getFloat(PointerBallistics.KEY_VIRTUAL_MOUSE_NORM_Y, 0.52f), 0.05f, 0.95f);
        }

        keyboard = new RemoteKeyboard(context, ui, actions, this::keyboardChanged);
        addView(keyboard, new LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(44), Gravity.BOTTOM));

        // Waiting indicator before first video frame
        waiting = ui.column();
        waiting.setMinimumWidth(ui.dp(200));
        waiting.setGravity(Gravity.CENTER);
        waiting.setPadding(ui.dp(22), ui.dp(20), ui.dp(22), ui.dp(20));
        waiting.setBackground(glassShape(ui, GLASS_SURFACE_92, GLASS_HAIRLINE, 16));
        waiting.setElevation(ui.dp(12));
        ProgressBar progress = new ProgressBar(context);
        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(GLASS_TEXT_PRIMARY));
        waiting.addView(progress, ui.size(28, 28));
        ui.gap(waiting, 12);
        TextView message = ui.text(L10n.tr("等待远端画面…"), 14, false);
        message.setTextColor(GLASS_TEXT_PRIMARY);
        message.setGravity(Gravity.CENTER);
        waiting.addView(message);
        addView(waiting, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Edge Quick-Action Dock
        edgeDock = ui.column();
        edgeDock.setGravity(Gravity.CENTER_HORIZONTAL);
        edgeDock.setElevation(ui.dp(10));
        edgeDock.setOnGenericMotionListener(CONSUME_MOUSE_BUTTONS);

        dockCollapseBtn = new FrameLayout(context);
        dockCollapseBtn.setClickable(true);
        dockCollapseBtn.setFocusable(false);
        dockCollapseBtn.setOnGenericMotionListener(CONSUME_MOUSE_BUTTONS);
        dockCollapseIcon = ui.icon("chevron_right", GLASS_ICON_MUTED);
        dockCollapseBtn.addView(dockCollapseIcon, new LayoutParams(ui.dp(16), ui.dp(16), Gravity.CENTER));
        attachDockDragAndTap(dockCollapseBtn, this::toggleDockCollapsed);
        edgeDock.addView(dockCollapseBtn, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(44)));

        dockButtonsBox = ui.column();
        dockButtonsBox.setPadding(ui.dp(2), 0, ui.dp(2), ui.dp(4));
        dockButtonsBox.addView(createDockAction("controls", L10n.tr("操作"), this::openDrawer));
        dockButtonsBox.addView(createDockAction("keyboard", L10n.tr("键盘"), this::toggleKeyboard));
        dockButtonsBox.addView(createDockAction("desktop", L10n.tr("显示桌面"), actions::showDesktop));
        dockButtonsBox.addView(createDockAction("multitask", L10n.tr("所有窗口"), actions::showAllWindows));
        edgeDock.addView(dockButtonsBox, new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        styleEdgeDock();
        addView(edgeDock, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT));

        // Slide-out Side Control Drawer + Scrim
        drawerScrim = new View(context);
        drawerScrim.setBackgroundColor(0x66000000);
        drawerScrim.setVisibility(GONE);
        drawerScrim.setAlpha(0f);
        drawerScrim.setClickable(true);
        drawerScrim.setOnClickListener(v -> closeDrawer());
        drawerScrim.setOnGenericMotionListener(CONSUME_MOUSE_BUTTONS);
        addView(drawerScrim, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        drawer = new SideControlDrawer(context, ui, keymapStore, settingsPrefs, actions, new SideControlDrawer.Host() {
            @Override public void closeDrawer() { SessionControls.this.closeDrawer(); }
            @Override public void openKeymapEditor() { SessionControls.this.openKeymapEditor(); }
            @Override public void onKeymapChanged() { keymapUpdated.run(); }
            @Override public void toggleVirtualMouse() { toggleMouse(); }
            @Override public void setVirtualMouseVisible(boolean visible) { SessionControls.this.setVirtualMouseVisible(visible); }
            @Override public boolean isVirtualMouseVisible() { return mouseVisible; }
            @Override public void openFilePanel(String page) { SessionControls.this.openFilePanel(page); }
            @Override public int fileCount() { return gameSession == null ? 0 : gameSession.files.size(); }
            @Override public java.io.File singleSaveableFile() {
                if (gameSession == null || gameSession.files.size() != 1) return null;
                SessionFiles.Transfer only = gameSession.files.get(0);
                return only.canSave() ? only.file : null;
            }
            @Override public boolean clipboardSyncEnabled() {
                return gameSession != null && gameSession.clipboardSync.enabled();
            }
            @Override public boolean keymapSyncBusy() { return actions.keymapSyncBusy(); }
            @Override public void toggleKeyboard() { SessionControls.this.toggleKeyboard(); }
        });
        drawer.setVisibility(GONE);
        drawer.setClickable(true);
        drawer.setOnGenericMotionListener(CONSUME_MOUSE_BUTTONS);
        int initialDrawerWidth = drawerWidth(getResources().getDisplayMetrics().widthPixels);
        LayoutParams drawerLp = new LayoutParams(initialDrawerWidth, LayoutParams.MATCH_PARENT, Gravity.END);
        int drawerMargin = ui.dp(8);
        drawerLp.setMargins(0, drawerMargin, drawerMargin, drawerMargin);
        addView(drawer, drawerLp);
    }

    private View createDockAction(String iconName, String title, Runnable action) {
        LinearLayout item = ui.column();
        item.setGravity(Gravity.CENTER);
        item.setMinimumWidth(ui.dp(44));
        item.setMinimumHeight(ui.dp(44));
        item.setPadding(ui.dp(2), ui.dp(4), ui.dp(2), ui.dp(4));
        item.addView(ui.icon(iconName, GLASS_TEXT_PRIMARY), ui.size(18, 18));
        ui.gap(item, 3);
        TextView label = ui.text(title, 9, false);
        label.setTextColor(GLASS_TEXT_SECONDARY);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER);
        label.setAutoSizeTextTypeUniformWithConfiguration(7, 9, 1, TypedValue.COMPLEX_UNIT_SP);
        item.addView(label, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(12)));
        item.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
        item.setContentDescription(title);
        item.setOnGenericMotionListener(CONSUME_MOUSE_BUTTONS);
        attachDockDragAndTap(item, action);
        return item;
    }

    // 设备专属设置启用时，把全局保存的边缘快捷栏位置复制进该设备档案。
    static void copyOrbPlacement(Context context, SharedPreferences.Editor edit) {
        SharedPreferences dock = context.getSharedPreferences("session_dock_v1", Context.MODE_PRIVATE);
        if (!dock.contains("dockNormY")) return;
        edit.putBoolean("dockRight", dock.getBoolean("dockRight", true))
                .putBoolean("dockCollapsed", dock.getBoolean("dockCollapsed", false))
                .putFloat("dockNormY", dock.getFloat("dockNormY", 0.28f));
    }

    // 边缘快捷栏位置既写回全局，也同步到设备专属档案（如果该档案已启用）。
    private void saveDockPlacement() {
        dockPrefs.edit()
                .putBoolean("dockRight", dockRight)
                .putBoolean("dockCollapsed", dockCollapsed)
                .putFloat("dockNormY", dockNormY)
                .apply();
        if (inputDefaults != null && inputDefaults != dockPrefs && inputDefaults.contains("dockNormY")) {
            inputDefaults.edit()
                    .putBoolean("dockRight", dockRight)
                    .putBoolean("dockCollapsed", dockCollapsed)
                    .putFloat("dockNormY", dockNormY)
                    .apply();
        }
    }

    private void toggleDockCollapsed() {
        dockCollapsed = !dockCollapsed;
        saveDockPlacement();
        styleEdgeDock();
        edgeDock.requestLayout();
        post(this::positionEdgeDock);
    }

    private void updateEdgeDockVisibility() {
        boolean hide = pictureInPicture || drawerOpen || keymapEditor != null || keyboard.isOpen() || filePanel != null;
        edgeDock.setVisibility(hide ? GONE : VISIBLE);
    }

    private void styleEdgeDock() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(dockCollapsed ? GLASS_SURFACE_COLLAPSED : GLASS_SURFACE_88);
        float r = ui.dp(dockCollapsed ? 12 : 14);
        if (dockRight) {
            bg.setCornerRadii(new float[]{r, r, 0, 0, 0, 0, r, r});
        } else {
            bg.setCornerRadii(new float[]{0, 0, r, r, r, r, 0, 0});
        }
        bg.setStroke(Math.max(1, ui.dp(0.75f)), GLASS_HAIRLINE);
        edgeDock.setBackground(bg);

        dockButtonsBox.setVisibility(dockCollapsed ? GONE : VISIBLE);
        LinearLayout.LayoutParams handleLp = (LinearLayout.LayoutParams) dockCollapseBtn.getLayoutParams();
        handleLp.width = ui.dp(dockCollapsed ? 24 : 48);
        handleLp.height = ui.dp(dockCollapsed ? 52 : 44);
        dockCollapseBtn.setLayoutParams(handleLp);

        String chevron = dockCollapsed
                ? (dockRight ? "chevron_left" : "chevron_right")
                : (dockRight ? "chevron_right" : "chevron_left");
        dockCollapseIcon.setName(chevron);
        dockCollapseBtn.setContentDescription(L10n.tr(dockCollapsed ? "展开快捷栏" : "收起快捷栏"));
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachDockDragAndTap(View view, Runnable tap) {
        view.setClickable(true);
        view.setFocusable(false);
        view.setOnClickListener(v -> tap.run());
        int slop = ui.dp(5);
        view.setOnTouchListener(new OnTouchListener() {
            int pointer = -1;
            float startRawX, startRawY, startDockX, startDockY;
            boolean moved;

            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        pointer = event.getPointerId(0);
                        startRawX = event.getRawX();
                        startRawY = event.getRawY();
                        startDockX = edgeDock.getTranslationX();
                        startDockY = edgeDock.getTranslationY();
                        moved = false;
                        animatePressScale(v, true);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (event.getPointerId(0) != pointer) break;
                        float dx = event.getRawX() - startRawX;
                        float dy = event.getRawY() - startRawY;
                        if (!moved && Math.hypot(dx, dy) <= slop) break;
                        if (!moved) {
                            moved = true;
                            animatePressScale(v, false);
                        }
                        int w = getWidth();
                        int h = getHeight();
                        if (w > 0 && h > 0) {
                            int padLeft = getPaddingLeft(), padRight = getPaddingRight();
                            int padTop = getPaddingTop(), padBottom = getPaddingBottom();
                            // edgeDock 为 SessionControls 直接子 View，layout 原点已被 padding 偏移到 (padLeft, padTop)。
                            float maxTx = Math.max(0f, w - padLeft - padRight - edgeDock.getWidth());
                            float minTy = ui.dp(6);
                            float maxTy = Math.max(minTy, h - padTop - padBottom - edgeDock.getHeight() - ui.dp(6));
                            float ntx = bound(startDockX + dx, 0f, maxTx);
                            float nty = bound(startDockY + dy, minTy, maxTy);
                            edgeDock.setTranslationX(ntx);
                            edgeDock.setTranslationY(nty);
                            float visualY = padTop + nty;
                            dockNormY = bound((visualY + edgeDock.getHeight() / 2f) / h, 0.08f, 0.88f);
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_POINTER_UP:
                        if (event.getPointerId(event.getActionIndex()) == pointer) {
                            pointer = -1;
                            animatePressScale(v, false);
                            if (!moved) {
                                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                                v.performClick();
                            } else {
                                snapDockToNearestEdge();
                            }
                        }
                        break;
                    case MotionEvent.ACTION_CANCEL:
                        pointer = -1;
                        animatePressScale(v, false);
                        if (moved) snapDockToNearestEdge();
                        break;
                }
                return true;
            }
        });
    }

    private void snapDockToNearestEdge() {
        int w = getWidth();
        if (w <= 0) return;
        int padLeft = getPaddingLeft(), padRight = getPaddingRight();
        float center = padLeft + edgeDock.getTranslationX() + edgeDock.getWidth() / 2f;
        boolean nextRight = center >= w / 2f;
        if (dockRight != nextRight) {
            dockRight = nextRight;
            styleEdgeDock();
        }
        saveDockPlacement();
        float targetX = dockRight ? Math.max(0f, w - padLeft - padRight - edgeDock.getWidth()) : 0f;
        edgeDock.animate()
                .translationX(targetX)
                .setDuration(160)
                .setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f))
                .start();
    }

    private void positionEdgeDock() {
        int w = getWidth();
        int h = getHeight();
        int dw = edgeDock.getMeasuredWidth();
        int dh = edgeDock.getMeasuredHeight();
        if (w <= 0 || h <= 0 || dw <= 0 || dh <= 0) return;
        int padLeft = getPaddingLeft(), padRight = getPaddingRight();
        int padTop = getPaddingTop(), padBottom = getPaddingBottom();
        float visualX = dockRight ? Math.max(padLeft, w - padRight - dw) : padLeft;
        float maxVisualY = h - padBottom - dh - ui.dp(6);
        if (keyboard.isOpen() && keyboard.getTop() > 0) {
            maxVisualY = Math.min(maxVisualY, keyboard.getTop() - dh - ui.dp(6));
        }
        float minVisualY = padTop + ui.dp(6);
        float visualY = bound(dockNormY * h - dh / 2f, minVisualY, Math.max(minVisualY, maxVisualY));
        if (!cutouts.isEmpty()) {
            // 停靠在摄像头旁时，让快捷栏紧贴挖孔上沿或下沿，避免遮住镜头区域。
            int free = SessionCutout.orbTop(cutouts, Math.round(visualX), Math.round(visualY), dw, dh,
                    Math.round(minVisualY), Math.round(maxVisualY));
            if (free >= 0) visualY = free;
        }
        edgeDock.setTranslationX(visualX - padLeft);
        edgeDock.setTranslationY(visualY - padTop);
    }

    private void finishCloseDrawer() {
        drawerClosing = false;
        drawerScrim.setVisibility(GONE);
        drawer.setVisibility(GONE);
        updateEdgeDockVisibility();
    }

    void openDrawer() {
        if (pictureInPicture) return;
        if (gameSession != null) gameSession.cancelTextFocus();
        cancelMouseInput();
        closeFilePanel(false);
        keymapUpdated.run();
        drawer.resetToMain();
        boolean wasVisible = drawer.getVisibility() == VISIBLE;
        drawerOpen = true;
        drawerClosing = false;
        updateEdgeDockVisibility();
        drawerScrim.setVisibility(VISIBLE);
        drawer.setVisibility(VISIBLE);
        drawerScrim.bringToFront();
        drawer.bringToFront();
        keyboard.bringToFront();

        int dw = drawerWidth(getWidth());
        ViewGroup.LayoutParams lp = drawer.getLayoutParams();
        lp.width = dw;
        drawer.setLayoutParams(lp);

        drawer.animate().setListener(null).cancel();
        drawerScrim.animate().setListener(null).cancel();
        // 关闭途中快速重开时保留当前位移与遮罩透明度，避免瞬移闪烁。
        if (!wasVisible) {
            drawer.setTranslationX(dw + ui.dp(8) + getPaddingRight());
            drawerScrim.setAlpha(0f);
        }
        drawerScrim.animate().alpha(1f).setDuration(200).start();
        drawer.animate()
                .translationX(0f)
                .setDuration(220)
                .setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f))
                .start();
        positionMouse();
        keymapUpdated.run();
    }

    void closeDrawer() {
        if (!drawerOpen) return;
        drawerOpen = false;
        drawerClosing = true;
        drawer.closeDialogs();
        int dw = drawerWidth(getWidth());
        drawerScrim.animate().setListener(null).cancel();
        drawer.animate().setListener(null).cancel();
        drawerScrim.animate().alpha(0f).setDuration(160).start();
        drawer.animate().translationX(dw + ui.dp(8) + getPaddingRight()).setDuration(180)
                .setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f))
                .setListener(new android.animation.AnimatorListenerAdapter() {
                    private boolean canceled;

                    @Override public void onAnimationCancel(android.animation.Animator animation) {
                        canceled = true;
                        if (!drawerOpen) drawerClosing = false;
                    }

                    @Override public void onAnimationEnd(android.animation.Animator animation) {
                        if (!canceled && !drawerOpen) finishCloseDrawer();
                    }
                }).start();
        positionMouse();
        keymapUpdated.run();
    }

    void attachKeymapEditorHost(FrameLayout host) {
        if (keymapEditorHost == host) return;
        if (keymapEditor != null) {
            removeKeymapEditorFromParent();
            ViewGroup nextHost = host != null ? host : this;
            nextHost.addView(keymapEditor, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            keymapEditor.bringToFront();
        }
        keymapEditorHost = host;
        syncKeymapEditorInsets();
    }

    private void removeKeymapEditorFromParent() {
        if (keymapEditor == null) return;
        android.view.ViewParent parent = keymapEditor.getParent();
        if (parent instanceof ViewGroup vg) {
            vg.removeView(keymapEditor);
        }
    }

    void syncKeymapEditorInsets() {
        if (keymapEditor == null) return;
        if (keymapEditor.getParent() == this) {
            keymapEditor.setSafeInsets(0, 0, 0, 0);
            return;
        }
        int[] off = fullScreenOffsets();
        keymapEditor.setSafeInsets(
                off[0] + getPaddingLeft(), off[1] + getPaddingTop(),
                off[2] + getPaddingRight(), off[3] + getPaddingBottom());
    }

    void openKeymapEditor() {
        if (keymapEditor != null || pictureInPicture) return;
        closeDrawer();
        closeKeyboard();
        cancelMouseInput();
        keymapEditor = new FloatingKeymapEditor(getContext(), ui, keymapStore, hostPlatform,
                new FloatingKeymapEditor.Listener() {
                    @Override public void onSaved() {
                        closeKeymapEditor();
                        drawer.refreshState();
                        keymapUpdated.run();
                    }

                    @Override public void onCancelled() {
                        closeKeymapEditor();
                    }
                });
        keymapEditor.setOnGenericMotionListener(CONSUME_MOUSE_BUTTONS);
        ViewGroup host = keymapEditorHost != null ? keymapEditorHost : this;
        host.addView(keymapEditor, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        syncKeymapEditorInsets();
        keymapEditor.bringToFront();
        updateEdgeDockVisibility();
        positionMouse();
        keymapUpdated.run();
    }

    private void closeKeymapEditor() {
        closeKeymapEditor(true);
    }

    private void closeKeymapEditor(boolean restoreMouse) {
        if (keymapEditor == null) return;
        removeKeymapEditorFromParent();
        keymapEditor = null;
        updateEdgeDockVisibility();
        if (restoreMouse) {
            positionMouse();
            keymapUpdated.run();
        }
    }

    void openFilePanel(String page) {
        if (gameSession == null || pictureInPicture) return;
        closeDrawer();
        closeKeyboard();
        cancelMouseInput();
        closeFilePanel(false);
        filePanelPage = "browser".equals(page) && !gameSession.isViewOnly() ? "browser" : "files";

        filePanelScrim = new View(getContext());
        filePanelScrim.setBackgroundColor(0x66000000);
        filePanelScrim.setClickable(true);
        filePanelScrim.setOnClickListener(v -> closeFilePanel());
        filePanelScrim.setOnGenericMotionListener(CONSUME_MOUSE_BUTTONS);
        addView(filePanelScrim, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        MobileUi glassUi = new MobileUi(getContext(), true);
        filePanel = glassUi.column();
        filePanel.setPadding(glassUi.dp(14), glassUi.dp(12), glassUi.dp(14), glassUi.dp(12));
        filePanel.setBackground(glassShape(glassUi, GLASS_SURFACE_92, Color.TRANSPARENT, 16));
        filePanel.setForeground(glassShape(glassUi, Color.TRANSPARENT, GLASS_HAIRLINE, 16));
        clipRounded(filePanel, glassUi.dp(16));
        filePanel.setElevation(glassUi.dp(12));
        filePanel.setClickable(true);
        filePanel.setOnGenericMotionListener(CONSUME_MOUSE_BUTTONS);

        LinearLayout header = glassUi.row();
        if ("browser".equals(filePanelPage)) {
            FrameLayout backBtn = new FrameLayout(getContext());
            backBtn.setBackground(glassShape(glassUi, GLASS_CONTROL, GLASS_HAIRLINE, 12));
            backBtn.addView(glassUi.icon("back", GLASS_TEXT_PRIMARY),
                    new LayoutParams(glassUi.dp(18), glassUi.dp(18), Gravity.CENTER));
            backBtn.setContentDescription(L10n.tr("文件传输"));
            backBtn.setClickable(true);
            backBtn.setFocusable(true);
            backBtn.setOnClickListener(v -> openFilePanel("files"));
            bindPressScale(backBtn);
            LinearLayout.LayoutParams blp = glassUi.size(38, 38);
            blp.rightMargin = glassUi.dp(8);
            header.addView(backBtn, blp);
        }
        TextView title = glassUi.text(L10n.tr("browser".equals(filePanelPage) ? "远端文件" : "文件传输"), 16, true);
        title.setTextColor(GLASS_TEXT_PRIMARY);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(title, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        FrameLayout closeBtn = new FrameLayout(getContext());
        closeBtn.setBackground(glassShape(glassUi, GLASS_CONTROL, GLASS_HAIRLINE, 12));
        closeBtn.addView(glassUi.icon("close", GLASS_TEXT_PRIMARY),
                new LayoutParams(glassUi.dp(18), glassUi.dp(18), Gravity.CENTER));
        closeBtn.setContentDescription(L10n.tr("关闭"));
        closeBtn.setClickable(true);
        closeBtn.setFocusable(true);
        closeBtn.setOnClickListener(v -> closeFilePanel());
        bindPressScale(closeBtn);
        header.addView(closeBtn, glassUi.size(38, 38));
        filePanel.addView(header);
        glassUi.gap(filePanel, 8);

        if ("browser".equals(filePanelPage)) {
            remoteList = new RemoteFileList(glassUi, filePanel, gameSession, () -> openFilePanel("files"));
        } else {
            if (!gameSession.isViewOnly()) {
                LinearLayout buttons = glassUi.row();
                View sendBtn = FileUi.button(glassUi, "upload", L10n.tr("发送文件"), Color.WHITE,
                        glassUi.primaryFill, actions::sendFile);
                bindPressScale(sendBtn);
                buttons.addView(sendBtn, new LinearLayout.LayoutParams(0, glassUi.dp(48), 1));
                buttons.addView(new View(getContext()), glassUi.size(10, 1));
                View browseBtn = FileUi.button(glassUi, "display", L10n.tr("远端文件"), GLASS_TEXT_PRIMARY,
                        GLASS_CONTROL, () -> openFilePanel("browser"));
                bindPressScale(browseBtn);
                buttons.addView(browseBtn, new LinearLayout.LayoutParams(0, glassUi.dp(48), 1));
                filePanel.addView(buttons);
                glassUi.gap(filePanel, 8);
            }
            fileList = new SessionFileList(glassUi, gameSession.files, actions::saveFile,
                    gameSession.isViewOnly() ? null : gameSession::retryFile);
            fileList.attach(filePanel);
        }

        LayoutParams lp = new LayoutParams(filePanelWidth(getWidth()), filePanelHeight(getHeight()), Gravity.CENTER);
        addView(filePanel, lp);
        filePanelScrim.bringToFront();
        filePanel.bringToFront();
        keyboard.bringToFront();
        updateEdgeDockVisibility();
        positionMouse();
        keymapUpdated.run();
    }

    private int filePanelWidth(int w) {
        if (w <= 0) return ui.dp(340);
        return Math.min(ui.dp(520), Math.max(ui.dp(160), w - ui.dp(12)));
    }

    private int filePanelHeight(int h) {
        if (h <= 0) return ui.dp(420);
        return Math.min(ui.dp(620), Math.max(ui.dp(160), h - ui.dp(12)));
    }

    private void closeFilePanel() {
        closeFilePanel(true);
    }

    private void closeFilePanel(boolean restoreMouse) {
        if (remoteList != null) {
            remoteList.close();
            remoteList = null;
        }
        fileList = null;
        if (filePanel != null) {
            removeView(filePanel);
            filePanel = null;
        }
        if (filePanelScrim != null) {
            removeView(filePanelScrim);
            filePanelScrim = null;
        }
        updateEdgeDockVisibility();
        if (restoreMouse) {
            positionMouse();
            keymapUpdated.run();
        }
    }

    boolean isOverlayBlockingKeymap() {
        return pictureInPicture || viewOnly || drawerOpen || keymapEditor != null
                || filePanel != null || waiting.getVisibility() == VISIBLE || gameActive;
    }

    /** Returns true if Back dismissed a panel, keyboard or released mouse capture. */
    boolean handleBack() {
        if (filePanel != null) {
            if ("browser".equals(filePanelPage)) openFilePanel("files");
            else closeFilePanel();
            return true;
        }
        if (keymapEditor != null) {
            closeKeymapEditor();
            return true;
        }
        if (drawerOpen) {
            if (!drawer.handleBack()) closeDrawer();
            return true;
        }
        if (gameVideo != null && gameVideo.releaseMouseCapture()) return true;
        return closeKeyboard();
    }

    void releaseTransientInputs() {
        cancelMouseInput();
        keyboard.releaseLockedModifiers();
    }

    void setExpandedMouseVisibilityListener(java.util.function.Consumer<Boolean> listener) {
        expandedMouseVisibilityListener = listener;
        notifyExpandedMouseVisibility();
    }

    private void notifyExpandedMouseVisibility() {
        boolean expandedVisible = mouseBar != null && mouseBar.isExpanded()
                && !pictureInPicture && !viewOnly && keymapEditor == null && filePanel == null
                && !drawerOpen && mouseVisible && waiting.getVisibility() == GONE;
        if (lastNotifiedExpandedMouseVisible != expandedVisible) {
            lastNotifiedExpandedMouseVisible = expandedVisible;
            if (expandedMouseVisibilityListener != null) {
                expandedMouseVisibilityListener.accept(expandedVisible);
            }
        }
    }

    void onCursorPositionChanged(float cursorPx, float cursorPy, boolean fromScreenTouch) {
        lastCursorX = cursorPx;
        lastCursorY = cursorPy;
        if (mouseBar != null && mouseBar.isExpanded() && mouseVisible) {
            positionMouse();
        }
    }

    void setRelative(boolean value) {
        relativeMode = value;
        mouseVisible = PointerBallistics.loadVirtualMouseVisible(settingsPrefs, value);
        drawer.setRelative(value);
        positionMouse();
    }

    void setVirtualMouseVisible(boolean value) {
        if (mouseVisible == value) return;
        cancelMouseInput();
        mouseVisible = value;
        PointerBallistics.saveVirtualMouseVisible(settingsPrefs, relativeMode, value);
        positionMouse();
        drawer.post(drawer::refreshState);
    }

    void setViewOnly(boolean value) {
        viewOnly = value;
        if (value) {
            releaseTransientInputs();
            closeKeyboard();
        } else {
            hideViewOnlyNotice();
        }
        drawer.refreshState();
        positionMouse();
        keymapUpdated.run();
    }

    void showViewOnlyNotice() {
        hideViewOnlyNotice();
        TextView notice = ui.text(L10n.tr("当前处于仅观看模式"), 14, true);
        notice.setGravity(Gravity.CENTER);
        notice.setTextColor(GLASS_TEXT_PRIMARY);
        notice.setMaxLines(2);
        notice.setEllipsize(android.text.TextUtils.TruncateAt.END);
        notice.setBackground(glassShape(ui, GLASS_SURFACE_92, GLASS_HAIRLINE, 22));
        notice.setElevation(ui.dp(10));
        notice.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), ui.dp(10));
        LayoutParams layout = new LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        layout.setMargins(ui.dp(16), ui.dp(56), ui.dp(16), 0);
        addView(notice, layout);
        viewOnlyNotice = notice;
        notice.postDelayed(this::hideViewOnlyNotice, 3000);
    }

    private void hideViewOnlyNotice() {
        if (viewOnlyNotice == null) return;
        removeView(viewOnlyNotice);
        viewOnlyNotice = null;
    }

    void refreshOrientation() {
        drawer.refreshState();
    }

    void setHostPlatform(String platform) {
        hostPlatform = platform == null ? "" : platform;
        macHost = "macos".equals(hostPlatform);
        knownHost = !hostPlatform.isEmpty() && !"unknown".equals(hostPlatform);
        keyboard.setPlatform(hostPlatform);
        drawer.setPlatform(hostPlatform);
    }

    boolean swapMacCtrlCmd() {
        return macHost && !gameActive && settingsPrefs != null
                && settingsPrefs.getBoolean(SWAP_MAC_CTRL_CMD_KEY, false);
    }

    @Override public boolean dispatchKeyEventPreIme(KeyEvent event) {
        // A local IME may consume a hardware key before Activity.dispatchKeyEvent.
        return (keyboard.editor.isFocused() && actions.preImeKey(event))
                || super.dispatchKeyEventPreIme(event);
    }

    void attachGamePad(NativeSession session, RemoteVideoView video) {
        attachGamePad(session, video, null);
    }

    void attachGamePad(NativeSession session, RemoteVideoView video, SharedPreferences defaults) {
        gameSession = session;
        gameVideo = video;
        video.desktopControls = this;
        inputDefaults = defaults != null ? defaults : settingsPrefs;
        if (inputDefaults.contains("dockNormY")) {
            dockRight = inputDefaults.getBoolean("dockRight", true);
            dockCollapsed = inputDefaults.getBoolean("dockCollapsed", false);
            dockNormY = bound(inputDefaults.getFloat("dockNormY", 0.28f), 0.08f, 0.88f);
            styleEdgeDock();
            post(this::positionEdgeDock);
        }
        gameMouseVisible = inputDefaults.getBoolean(VirtualMousePreference.GAME_KEY, false);
        updateAutoKeyboard();
        if (session != null && !session.isViewOnly() && inputDefaults.getBoolean("gameMode", false)) setGameActive(true);
        refreshTouchCapability();
        video.setStreamFrameRate(settings.applied.frameRate);
    }

    void refreshTouchCapability() {
        if (gameVideo == null || gameSession == null) return;
        gameVideo.setNativeTouch(!gameSession.isViewOnly() && !gameActive
                && inputDefaults != null && inputDefaults.getBoolean("nativeTouch", false));
        positionMouse();
    }

    private void setGameActive(boolean active) {
        if (active != gameActive) actions.releasePhysicalKeys();
        gameActive = active;
        updateAutoKeyboard();
        if (gameVideo != null) {
            gameVideo.setGameMode(gameActive);
            if (gameActive) {
                gameVideo.setFixedMousePointer(false);
            } else {
                gameVideo.setFixedMousePointer(settingsPrefs.getBoolean(VirtualMousePreference.FIXED_POINTER_KEY, false));
            }
        }
        if (gamePad == null && active && gameSession != null && gameVideo != null && gameVideo.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) gameVideo.getParent();
            gamePad = new GamePadView(getContext(), gameSession, gameVideo, this::acceptsGameInput, this::positionMouse);
            gamePad.setOnGenericMotionListener(CONSUME_MOUSE_BUTTONS);
            parent.addView(gamePad, parent.indexOfChild(gameVideo) + 1, new ViewGroup.LayoutParams(-1, -1));
            updateGamePadInsets();
        }
        if (!active && gamePad != null) gamePad.setEditing(false);
        updateGamePadVisibility();
        positionMouse();
    }

    private void updateGamePadInsets() {
        if (gamePad != null)
            gamePad.setControlInsets(getPaddingLeft(), getPaddingTop(), getPaddingRight(), getPaddingBottom());
    }
    private void updateGamePadVisibility() {
        if (gamePad != null) {
            gamePad.setVisibility(gameActive && !pictureInPicture && waiting.getVisibility() == GONE ? VISIBLE : GONE);
        }
    }

    private boolean acceptsGameInput() {
        return gameActive && !pictureInPicture && !keyboard.isOpen()
                && !drawerOpen && keymapEditor == null && filePanel == null
                && waiting.getVisibility() == GONE;
    }

    @Override public boolean allowsMouseCapture() {
        return acceptsTouchpadScroll() && !pictureInPicture && !keyboard.isOpen() && !drawerOpen
                && filePanel == null && keymapEditor == null;
    }

    @Override public void desktopCaptureChanged(boolean captured) {
        if (mouseBar != null) positionMouse();
    }

    @Override public boolean handleCapturedMouse(float px, float py, MotionEvent event) {
        // Let open overlays close on outside click; never forward captured desktop clicks to the remote.
        if (drawerOpen) {
            if (!insideView(drawer, px, py) && isPrimaryPress(event)) closeDrawer();
            return true;
        }
        if (filePanel != null) {
            if (!insideView(filePanel, px, py) && isPrimaryPress(event)) closeFilePanel();
            return true;
        }
        if (keymapEditor != null) return true;
        if (edgeDock.getVisibility() == VISIBLE && insideView(edgeDock, px, py)) {
            if (isPrimaryPress(event)) {
                if (gameVideo != null) gameVideo.releaseMouseCapture();
                openDrawer();
            }
            return true;
        }
        return false;
    }

    private static boolean isPrimaryPress(MotionEvent event) {
        int action = event.getActionMasked();
        return (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS)
                && ((event.getButtonState() | event.getActionButton()) & MotionEvent.BUTTON_PRIMARY) != 0;
    }

    private static boolean insideView(View view, float px, float py) {
        return view.getVisibility() == VISIBLE && px >= view.getLeft() && px < view.getRight()
                && py >= view.getTop() && py < view.getBottom();
    }

    boolean toggleMouseCapture() {
        return gameActive && gamePad != null
                ? gamePad.toggleMouseCapture()
                : gameVideo != null && gameVideo.toggleMouseCapture();
    }

    void attachMouseBar(FrameLayout safeArea, int controlsIndex, VirtualMouseBar bar) {
        mouseBar = bar;
        bar.setOnGenericMotionListener(CONSUME_MOUSE_BUTTONS);
        boolean initialExpanded = settingsPrefs.getBoolean(PointerBallistics.KEY_VIRTUAL_MOUSE_EXPANDED, false);
        bar.setExpanded(initialExpanded);
        safeArea.addView(bar, controlsIndex, new FrameLayout.LayoutParams(
                ui.dp(bar.currentWidthDp()), ui.dp(bar.currentHeightDp()), Gravity.TOP | Gravity.LEFT));
        bar.setPositionHost(new VirtualMouseBar.PositionHost() {
            @Override public void moveCollapsedBy(float dx, float dy) {
                float curX = Float.isNaN(collapsedMouseX) ? bar.getTranslationX() : collapsedMouseX;
                float curY = Float.isNaN(collapsedMouseY) ? bar.getTranslationY() : collapsedMouseY;
                collapsedMouseX = curX + dx;
                collapsedMouseY = curY + dy;
                int w = getWidth();
                int h = getHeight();
                if (w > 0 && h > 0) {
                    float barW = ui.dp(bar.currentWidthDp());
                    float barH = ui.dp(bar.currentHeightDp());
                    collapsedNormX = bound((collapsedMouseX + barW * 0.5f) / w, 0.03f, 0.97f);
                    collapsedNormY = bound((collapsedMouseY + barH * 0.5f) / h, 0.05f, 0.95f);
                }
                positionMouse();
            }

            @Override public void onCollapsedDragEnd() {
                if (!Float.isNaN(collapsedNormX) && !Float.isNaN(collapsedNormY)) {
                    settingsPrefs.edit()
                            .putFloat(PointerBallistics.KEY_VIRTUAL_MOUSE_NORM_X, collapsedNormX)
                            .putFloat(PointerBallistics.KEY_VIRTUAL_MOUSE_NORM_Y, collapsedNormY)
                            .apply();
                }
            }

            @Override public void onCoupledDragEnd() {
                positionMouse();
            }

            @Override public void onStateChanged() {
                boolean nowExpanded = bar.isExpanded();
                settingsPrefs.edit()
                        .putBoolean(PointerBallistics.KEY_VIRTUAL_MOUSE_EXPANDED, nowExpanded)
                        .apply();
                float prevX = bar.getTranslationX();
                float prevY = bar.getTranslationY();
                ViewGroup.LayoutParams lp = bar.getLayoutParams();
                int nextW = ui.dp(bar.currentWidthDp());
                int nextH = ui.dp(bar.currentHeightDp());
                if (lp.width != nextW || lp.height != nextH) {
                    lp.width = nextW;
                    lp.height = nextH;
                    bar.setLayoutParams(lp);
                }
                int w = getWidth();
                int h = getHeight();
                if (nowExpanded) {
                    // Expanding from the collapsed mini-mouse: move the remote cursor to the
                    // mini-mouse's current spot so the expanded mouse opens right where the user dragged it.
                    float anchorX = !Float.isNaN(collapsedMouseX) ? collapsedMouseX : prevX;
                    float anchorY = !Float.isNaN(collapsedMouseY) ? collapsedMouseY : prevY;
                    if (gameVideo != null && Float.isFinite(anchorX) && Float.isFinite(anchorY) && w > 0 && h > 0) {
                        int parentLeft = bar.getParent() instanceof View
                                ? ((View) bar.getParent()).getLeft() + ((View) bar.getParent()).getPaddingLeft() : 0;
                        int parentTop = bar.getParent() instanceof View
                                ? ((View) bar.getParent()).getTop() + ((View) bar.getParent()).getPaddingTop() : 0;
                        float targetCursorX = anchorX + parentLeft - ui.dp(bar.coupledOffsetXDp());
                        float targetCursorY = anchorY + parentTop - ui.dp(bar.coupledOffsetYDp());
                        gameVideo.moveCursorToScreenPosition(targetCursorX, targetCursorY);
                    }
                } else {
                    // Collapsing from the expanded mouse: park the mini-mouse right where the expanded
                    // mouse was (clamped inside screen bounds so it stays reachable if pulled off-edge).
                    if (Float.isFinite(prevX) && Float.isFinite(prevY) && w > 0 && h > 0) {
                        float margin = ui.dp(6);
                        collapsedMouseX = bound(prevX, margin, Math.max(margin, w - nextW - margin));
                        collapsedMouseY = bound(prevY, margin, Math.max(margin, h - nextH - margin));
                        collapsedNormX = bound((collapsedMouseX + nextW * 0.5f) / w, 0.03f, 0.97f);
                        collapsedNormY = bound((collapsedMouseY + nextH * 0.5f) / h, 0.05f, 0.95f);
                        settingsPrefs.edit()
                                .putFloat(PointerBallistics.KEY_VIRTUAL_MOUSE_NORM_X, collapsedNormX)
                                .putFloat(PointerBallistics.KEY_VIRTUAL_MOUSE_NORM_Y, collapsedNormY)
                                .apply();
                    }
                }
                positionMouse();
            }
        });
        bar.setVisibility(GONE);
    }

    void cancelMouseInput() {
        if (gameVideo != null) gameVideo.releaseMouse();
        if (mouseBar != null) mouseBar.cancelInput();
        if (gameActive && gamePad != null) gamePad.release();
    }

    void setPictureInPicture(boolean value) {
        pictureInPicture = value;
        if (value) {
            releaseTransientInputs();
            closeFilePanel(false);
            closeKeymapEditor();
            closeDrawer();
            closeKeyboard();
        }
        setVisibility(value ? GONE : VISIBLE);
        updateEdgeDockVisibility();
        updateGamePadVisibility();
        positionMouse();
    }

    private void toggleMouse() {
        setVirtualMouseVisible(!mouseVisible);
    }

    private void positionMouse() {
        if (mouseBar == null) return;
        boolean visible = !pictureInPicture && !viewOnly && keymapEditor == null && filePanel == null
                && !drawerOpen && mouseVisible && waiting.getVisibility() == GONE;
        if (gameActive && !mouseVisible) visible = false;
        notifyExpandedMouseVisibility();
        if (!visible) {
            if (mouseBar.getVisibility() == VISIBLE) cancelMouseInput();
            mouseBar.animate().cancel();
            mouseBar.setVisibility(GONE);
            if (gameVideo != null) gameVideo.setVirtualMouseReserve(0f, 0f);
            updateMouseGestureExclusion(false);
            return;
        }
        int w = getWidth();
        int h = getHeight();
        float barW = ui.dp(mouseBar.currentWidthDp());
        float barH = ui.dp(mouseBar.currentHeightDp());
        if (w <= 0 || h <= 0) return;

        float margin = ui.dp(6);
        float gap = ui.dp(6);
        int padLeft = getPaddingLeft(), padRight = getPaddingRight();
        int padTop = getPaddingTop(), padBottom = getPaddingBottom();
        float minX = padLeft + margin, minY = padTop + margin;
        float maxBottomLimit = h - padBottom - margin;
        if (keyboard.isOpen() && keyboard.getTop() > 0) {
            maxBottomLimit = Math.min(maxBottomLimit, keyboard.getTop() - gap);
        }

        if (mouseBar.isExpanded()) {
            // UU Remote-aligned two-stage edge behavior:
            // 1) Desktop viewport shifts left/up to keep edge targets (taskbar / close button) reachable.
            // 2) Once viewport reaches its shift limit, the mouse body parks inside screen bounds while
            //    the remote cursor tip continues all the way to the screen edge (0..1).
            float bodyW = ui.dp(mouseBar.bodyWidthDp());
            float bodyH = ui.dp(mouseBar.bodyHeightDp());
            float offsetX = ui.dp(mouseBar.coupledOffsetXDp());
            float offsetY = ui.dp(mouseBar.coupledOffsetYDp());
            if (gameVideo != null) {
                gameVideo.setVirtualMouseReserve(bodyW + offsetX + margin, bodyH + Math.max(0f, offsetY) + margin);
            }
            float cx = Float.isNaN(lastCursorX) ? w * 0.5f : lastCursorX;
            float cy = Float.isNaN(lastCursorY) ? h * 0.5f : lastCursorY;
            float rawX = PointerBallistics.coupledMouseCoord(cx, offsetX);
            float rawY = PointerBallistics.coupledMouseCoord(cy, offsetY);
            float clampedX = bound(rawX, minX, Math.max(minX, w - padRight - bodyW - margin));
            float clampedY = bound(rawY, minY, Math.max(minY, maxBottomLimit - bodyH));
            mouseBar.animate().cancel();
            mouseBar.setTranslationX(clampedX);
            mouseBar.setTranslationY(clampedY);
            mouseBar.setVisibility(VISIBLE);
            updateMouseGestureExclusion(true);
        } else {
            if (gameVideo != null) gameVideo.setVirtualMouseReserve(0f, 0f);
            // Collapsed mini mouse badge: park at user's chosen spot (default: right margin beside dock).
            float rawX;
            float rawY;
            if (!Float.isNaN(collapsedMouseX) && !Float.isNaN(collapsedMouseY)) {
                rawX = collapsedMouseX;
                rawY = collapsedMouseY;
            } else if (!Float.isNaN(collapsedNormX) && !Float.isNaN(collapsedNormY)) {
                rawX = collapsedNormX * w - barW * 0.5f;
                rawY = collapsedNormY * h - barH * 0.5f;
            } else {
                rawX = dockRight ? (w - padRight - barW - ui.dp(56)) : (padLeft + ui.dp(12));
                rawY = h * 0.52f - barH * 0.5f;
            }
            float maxY = Math.max(minY, maxBottomLimit - barH);
            float clampedX = bound(rawX, minX, Math.max(minX, w - padRight - barW - margin));
            float clampedY = bound(rawY, minY, maxY);
            collapsedMouseX = clampedX;
            collapsedMouseY = clampedY;
            mouseBar.animate().cancel();
            mouseBar.setTranslationX(clampedX);
            mouseBar.setTranslationY(clampedY);
            mouseBar.setVisibility(VISIBLE);
            updateMouseGestureExclusion(true);
        }
    }

    private void updateMouseGestureExclusion(boolean visible) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q || mouseBar == null) return;
        if (!visible) {
            mouseBar.setSystemGestureExclusionRects(java.util.Collections.emptyList());
            return;
        }
        int bw = ui.dp(mouseBar.currentWidthDp());
        int bh = ui.dp(mouseBar.currentHeightDp());
        mouseBar.setSystemGestureExclusionRects(java.util.Collections.singletonList(
                new android.graphics.Rect(0, 0, Math.max(1, bw), Math.max(1, bh))));
    }

    boolean menuOpen() { return drawerOpen || keymapEditor != null || filePanel != null; }

    boolean dismissPanelOnBack() { return handleBack(); }

    void showControlsMenu() { openDrawer(); }

    boolean acceptsTouchpadScroll() {
        return !drawerOpen && keymapEditor == null && filePanel == null && waiting.getVisibility() == GONE;
    }

    boolean acceptsRemappedMouseButton() {
        return acceptsTouchpadScroll() && !keyboard.isOpen()
                && (!gameActive || (gameVideo != null && gameVideo.mouseCaptured()));
    }

    void closeFileBrowser() {
        if (remoteList != null) closeFilePanel();
    }

    void fileBrowserChanged(org.json.JSONObject event) {
        if (remoteList != null) remoteList.receive(event);
    }

    void setMuted(boolean value) {
        drawer.setMuted(value);
    }

    void videoSize(int width, int height) {
        waiting.setVisibility(GONE);
        updateGamePadVisibility();
        positionMouse();
        keymapUpdated.run();
    }

    void resetVideoStatistics() {
        RemoteNetworkStatistics.Snapshot empty = new RemoteNetworkStatistics().snapshot(0);
        statistics(empty);
    }

    void statistics(RemoteNetworkStatistics.Snapshot value) {
        drawer.setNetwork(value);
    }

    void videoSettings(RemoteVideoSettings value) {
        settings = value;
        if (gameVideo != null) gameVideo.setStreamFrameRate(value.applied.frameRate);
        drawer.setVideoSettings(value);
    }

    void displayResolutions(RemoteDisplayResolutions value, int display) {
        drawer.setDisplayResolutions(value, display);
    }

    void privacyScreen(RemotePrivacyScreen value) {
        drawer.setPrivacy(value);
    }

    void filesChanged() {
        if (gameSession == null) return;
        if (fileList != null) fileList.notifyDataSetChanged();
        SessionFiles files = gameSession.files;
        String send = files.sendStatus();
        String receive = files.receiveStatus();
        StringBuilder sb = new StringBuilder();
        if (!send.isEmpty()) sb.append(send);
        if (!receive.isEmpty()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(receive);
        }
        drawer.setFileStatus(sb.toString(), files.size() > 0);
        drawer.refreshState();
    }

    void videoBottomChanged(int bottom) { }

    void fileStatus(String status, boolean received) {
        drawer.setFileStatus(status, received);
    }

    private void updateAutoKeyboard() {
        if (gameSession == null) return;
        gameSession.cancelTextFocus();
        gameSession.autoKeyboard = !gameActive && !keyboard.isOpen()
                && (inputDefaults == null || inputDefaults.getBoolean(AUTO_KEYBOARD, false));
    }

    private void keyboardChanged() {
        updateAutoKeyboard();
        updateEdgeDockVisibility();
        requestLayout();
        positionMouse();
        positionEdgeDock();
    }

    void showKeyboardForTextField() {
        if (keyboard.isOpen() || gameActive || pictureInPicture || drawerOpen || filePanel != null
                || keymapEditor != null || gameSession == null || gameSession.isViewOnly() || viewOnly
                || !gameSession.autoKeyboard) return;
        Configuration config = getResources().getConfiguration();
        if (config.keyboard == Configuration.KEYBOARD_QWERTY
                && config.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO) return;
        closeDrawer();
        keyboard.bringToFront();
        keyboard.open();
    }

    boolean closeKeyboard() {
        boolean closed = keyboard.close();
        updateAutoKeyboard();
        updateEdgeDockVisibility();
        return closed;
    }

    void resetKeyboardContext() {
        keyboard.resetContext();
    }

    void keyboardInsets(int height, boolean visible, int navigation) {
        keyboard.updateInsets(height, visible, navigation);
    }

    void setSafeHorizontalInsets(int leftPx, int rightPx) {
        int nextLeft = Math.max(0, leftPx);
        int nextRight = Math.max(0, rightPx);
        if (safeLeftPx == nextLeft && safeRightPx == nextRight) return;
        safeLeftPx = nextLeft;
        safeRightPx = nextRight;
        keyboard.setSafeHorizontalPadding(safeLeftPx, safeRightPx);
        if (keyboard.isOpen()) requestLayout();
    }

    void toggleKeyboard() {
        if (viewOnly) return;
        closeDrawer();
        keyboard.bringToFront();
        keyboard.toggle();
        updateAutoKeyboard();
    }

    private int drawerWidth(int viewportWidth) {
        int screen = getResources().getDisplayMetrics().widthPixels;
        int availableW = viewportWidth > 0 ? viewportWidth : screen;
        return Math.max(ui.dp(200), Math.min(ui.dp(336), (int) ((availableW - ui.dp(16)) * 0.88f)));
    }

    void constrainPanels() {
        cancelMouseInput();
        if (!drawerOpen && drawer.getVisibility() == VISIBLE && !drawerClosing) {
            finishCloseDrawer();
        }
        if (drawerOpen) {
            ViewGroup.LayoutParams lp = drawer.getLayoutParams();
            lp.width = drawerWidth(getWidth());
            drawer.setLayoutParams(lp);
            drawer.setTranslationX(0f);
        }
        if (filePanel != null) {
            ViewGroup.LayoutParams flp = filePanel.getLayoutParams();
            flp.width = filePanelWidth(getWidth());
            flp.height = filePanelHeight(getHeight());
            filePanel.setLayoutParams(flp);
        }
        if (keyboard.isOpen()) requestLayout();
        syncKeymapEditorInsets();
        positionEdgeDock();
        positionMouse();
    }

    private int[] fullScreenOffsets() {
        int offL = 0, offT = 0, offR = 0, offB = 0;
        android.view.ViewParent p1 = getParent();
        if (p1 instanceof View rootV) {
            android.view.ViewParent p2 = rootV.getParent();
            if (p2 instanceof View safeV) {
                offL = safeV.getPaddingLeft();
                offT = safeV.getPaddingTop();
                offR = safeV.getPaddingRight();
                offB = safeV.getPaddingBottom();
            }
        }
        return new int[]{offL, offT, offR, offB};
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(widthSpec, heightSpec);
        boolean resized = false;
        int targetDrawerW = drawerWidth(getMeasuredWidth());
        ViewGroup.LayoutParams dlp = drawer.getLayoutParams();
        if (dlp.width != targetDrawerW) {
            dlp.width = targetDrawerW;
            resized = true;
        }
        if (keyboard.isOpen()) {
            LayoutParams p = (LayoutParams) keyboard.getLayoutParams();
            int height = keyboard.preferredHeight();
            int inset = keyboard.bottomInset();
            int fullW = getMeasuredWidth() + safeLeftPx + safeRightPx;
            if (p.height != height || p.bottomMargin != inset || p.width != fullW) {
                p.width = fullW;
                p.height = height;
                p.bottomMargin = inset;
                resized = true;
            }
        }
        if (resized) super.onMeasure(widthSpec, heightSpec);
        if (keyboard.isOpen() && (safeLeftPx > 0 || safeRightPx > 0)) {
            int fullW = getMeasuredWidth() + safeLeftPx + safeRightPx;
            keyboard.measure(
                    MeasureSpec.makeMeasureSpec(fullW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(keyboard.preferredHeight(), MeasureSpec.EXACTLY));
        }
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        // 摄像头挖孔旁的空隙也要能拦截点击，避免误触穿透到远端桌面。
        if (drawerScrim != null) drawerScrim.layout(0, 0, getWidth(), getHeight());
        if (filePanelScrim != null) filePanelScrim.layout(0, 0, getWidth(), getHeight());
        if (keyboard.isOpen() && (safeLeftPx > 0 || safeRightPx > 0)) {
            keyboard.layout(-safeLeftPx, keyboard.getTop(), getWidth() + safeRightPx, keyboard.getBottom());
        }
        syncKeymapEditorInsets();
        keyboardInsetChanged.accept(keyboard.isOpen() ? getHeight() - keyboard.getTop() : 0);
        positionEdgeDock();
        positionMouse();
    }

    // 让面板始终留在安全区域内；边缘快捷栏则可以停靠在摄像头旁边。
    @android.annotation.TargetApi(30)
    void setCutouts(DisplayCutout display, android.graphics.Insets safe, android.graphics.Insets pad) {
        setClipToPadding(false);
        setPadding(safe.left - pad.left, safe.top - pad.top, safe.right - pad.right, safe.bottom - pad.bottom);
        updateGamePadInsets();
        syncKeymapEditorInsets();
        List<SessionCutout> next = new ArrayList<>();
        if (display != null) {
            int gap = ui.dp(4);
            for (Rect r : display.getBoundingRects()) {
                next.add(new SessionCutout(r.left - pad.left - gap, r.top - pad.top - gap,
                        r.right - pad.left + gap, r.bottom - pad.top + gap));
            }
        }
        if (!cutouts.equals(next)) {
            cutouts.clear();
            cutouts.addAll(next);
            requestLayout();
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused) releaseTransientInputs();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (android.os.Build.VERSION.SDK_INT < 30) {
            getViewTreeObserver().addOnGlobalLayoutListener(legacyKeyboardLayout);
        }
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalLayoutListener(legacyKeyboardLayout);
        releaseTransientInputs();
        closeKeymapEditor(false);
        closeFilePanel(false);
        drawer.animate().setListener(null).cancel();
        drawerScrim.animate().setListener(null).cancel();
        drawerClosing = false;
        if (!drawerOpen && drawer.getVisibility() == VISIBLE && !drawerClosing) {
            finishCloseDrawer();
        }
        drawer.closeDialogs();
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (!drawerOpen && drawer.getVisibility() == VISIBLE && !drawerClosing) {
            finishCloseDrawer();
        }
        post(this::constrainPanels);
    }

    private static float bound(float value, float min, float max) {
        return Math.max(min, Math.min(value, Math.max(min, max)));
    }

    // Android dispatches mouse button events separately from the DOWN/UP handled by local controls.
    private static final OnGenericMotionListener CONSUME_MOUSE_BUTTONS = (v, event) -> {
        int action = event.getActionMasked();
        return (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE)
                && RemoteVideoView.isMouse(event);
    };
}
