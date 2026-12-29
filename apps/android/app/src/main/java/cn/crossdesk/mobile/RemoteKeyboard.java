package cn.crossdesk.mobile;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.SparseIntArray;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Unified 3-tab bottom keyboard modeled after UU Remote's minimal top tab bar:
 * Tab 0: 输入法 (single 40dp symmetric tab bar with an invisible 1dp IME proxy for pass-through input)
 * Tab 1: 快捷键 (dark shortcut grid with top action strip for +Add / Edit / Reset / Done)
 * Tab 2: 电脑键盘 (sub-page bar + sticky modifiers + dark keycaps)
 */
@SuppressLint("ViewConstructor")
final class RemoteKeyboard extends LinearLayout {
    static final int TAB_IME = 0;
    static final int TAB_SHORTCUTS = 1;
    static final int TAB_PC_KEYBOARD = 2;

    static final int SUBPAGE_MAIN = 0;
    static final int SUBPAGE_FUNC_SYM = 1;
    static final int SUBPAGE_CN_PUNCT = 2;
    static final int SUBPAGE_NUMPAD = 3;

    private static final String[] SUBPAGE_TITLES = {"主键盘", "功能符号", "中文标点", "小键盘"};

    private static final int COLOR_HEADER_BG = SessionControls.GLASS_SURFACE_92;
    private static final int COLOR_KEYS_BG = 0xFF121215;
    private static final int COLOR_KEY_NORMAL = 0xFF24242B;
    private static final int COLOR_KEY_FUNCTION = 0xFF1A1A20;
    private static final int COLOR_ACCENT_BLUE = SessionControls.GLASS_ACCENT;
    private static final int COLOR_TAB_TEXT = SessionControls.GLASS_TEXT_PRIMARY;
    private static final long AUTO_CLOSE_IME_DELAY_MS = 600L;

    private final MobileUi ui;
    private final SessionControls.Actions actions;
    final RemoteKeyboardInput editor;
    private final Runnable changed;
    private final Handler repeatHandler = new Handler(Looper.getMainLooper());
    private Runnable activeRepeatTask;

    private final LinearLayout toolbar;
    private final FrameLayout header;
    private final TextView[] mainTabs = new TextView[3];
    private final View[] mainTabIndicators = new View[3];
    private final LinearLayout shortcutActionsBox;
    private final TextView addShortcutBtn, editShortcutBtn, resetShortcutBtn, doneShortcutBtn;

    private final LinearLayout keys;
    private final RemoteShortcutPanel shortcutPanel;

    private String hostPlatform = "windows";
    private int activeTab = TAB_IME;
    private int pcSubPage = SUBPAGE_MAIN;
    private boolean stickyComboMode;
    private final Set<Integer> oneShotModifiers = new LinkedHashSet<>();
    private final Set<Integer> lockedModifiers = new LinkedHashSet<>();

    private final SparseIntArray heights = new SparseIntArray();
    private boolean opened, computer, imeVisible;
    private boolean imeSeenVisibleInOpenSession;
    private long imeOpenUptimeMs;
    private int imeHeight, navigationBottom, layoutWidth, layoutHeight, lastInsetsHeight = -1, lastInsetsKey;
    private int safeLeftPx, safeRightPx;
    private final Runnable autoCloseOnImeHide = () -> {
        if (opened && !computer && !imeVisible) close();
    };

    RemoteKeyboard(Context context, MobileUi ui, SessionControls.Actions actions, Runnable changed) {
        super(context);
        this.ui = ui;
        this.actions = actions;
        this.changed = changed;
        setOrientation(VERTICAL);
        setVisibility(GONE);
        setClickable(true);
        setFocusable(false);
        setMotionEventSplittingEnabled(true);
        setClipChildren(false);
        setClipToPadding(false);

        editor = new RemoteKeyboardInput(context, new RemoteKeyboardInput.Sender() {
            public boolean edit(int count, String text) { return actions.textEdit(count, text); }
            public void key(int code) { actions.key(code); }
            public boolean paste(String text) { return actions.pasteText(text); }
        });
        shortcutPanel = new RemoteShortcutPanel(context, ui, this::sendShortcut, () -> {
            layoutWidth = layoutHeight = 0;
            render();
            changed.run();
        });

        // 1. Single 40dp UU-style symmetric top tab bar (#23262E with 1px hairline top divider)
        header = new FrameLayout(context);
        header.setBackgroundColor(COLOR_HEADER_BG);
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(40)));

        // Invisible 1dp IME proxy lives at the bottom layer of the header and never leaves VISIBLE.
        header.addView(editor, 0, new FrameLayout.LayoutParams(ui.dp(1), ui.dp(1), Gravity.TOP | Gravity.START));

        View topLine = new View(context);
        topLine.setBackgroundColor(SessionControls.GLASS_HAIRLINE);
        header.addView(topLine, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, 1, Gravity.TOP));

        toolbar = ui.row();
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(toolbar, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // Left 44dp spacer matches the right close button width so the 3 tabs (and 快捷键) are perfectly centered.
        toolbar.addView(new View(context), new LayoutParams(ui.dp(44), ui.dp(1)));

        String[] tabTitles = {L10n.tr("输入法"), L10n.tr("快捷键"), L10n.tr("电脑键盘")};
        for (int i = 0; i < 3; i++) {
            final int tabIdx = i;
            FrameLayout tab = new FrameLayout(context);
            tab.setClickable(true);
            tab.setFocusable(false);

            TextView label = new TextView(context);
            label.setText(tabTitles[i]);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            label.setMaxLines(1);
            label.setSingleLine(true);
            label.setIncludeFontPadding(false);
            label.setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1, TypedValue.COMPLEX_UNIT_SP);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setGravity(Gravity.CENTER);
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            label.setBackground(null);
            tab.addView(label, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));

            View indicator = new View(context);
            GradientDrawable indicatorBg = new GradientDrawable();
            indicatorBg.setColor(COLOR_ACCENT_BLUE);
            indicatorBg.setCornerRadius(ui.dp(1.25f));
            indicator.setBackground(indicatorBg);
            indicator.setVisibility(INVISIBLE);
            tab.addView(indicator, new FrameLayout.LayoutParams(
                    ui.dp(44), ui.dp(2.5f), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

            mainTabs[i] = label;
            mainTabIndicators[i] = indicator;
            tab.setOnClickListener(v -> {
                feedback(v);
                selectTab(tabIdx);
            });
            toolbar.addView(tab, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        }

        // 右侧圆形关闭按钮：深色玻璃控制底色 + 浅色关闭图标，避免浅灰圆在深色标题栏上割裂。
        FrameLayout hide = new FrameLayout(context);
        hide.setContentDescription(L10n.tr("收起键盘"));
        hide.setClickable(true);
        hide.setFocusable(false);
        FrameLayout circle = new FrameLayout(context);
        circle.setBackground(SessionControls.glassShape(ui, SessionControls.GLASS_CONTROL,
                SessionControls.GLASS_HAIRLINE, 11));
        circle.addView(ui.icon("close", SessionControls.GLASS_TEXT_PRIMARY),
                new FrameLayout.LayoutParams(ui.dp(11), ui.dp(11), Gravity.CENTER));
        hide.addView(circle, new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER));
        hide.setOnClickListener(v -> {
            feedback(v);
            close();
        });
        toolbar.addView(hide, new LayoutParams(ui.dp(44), ui.dp(40)));

        // 2. Contextual action strip for 快捷键 tab (lives at the top of the keys area, not in the header)
        shortcutActionsBox = ui.row();
        shortcutActionsBox.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        shortcutActionsBox.setPadding(0, 0, ui.dp(3), 0);
        addShortcutBtn = smallButton("+ " + L10n.tr("添加"), shortcutPanel::openAddDialog);
        editShortcutBtn = smallButton(L10n.tr("编辑"), () -> shortcutPanel.setEditing(true));
        resetShortcutBtn = smallButton(L10n.tr("还原"), shortcutPanel::promptResetDefaults);
        doneShortcutBtn = smallButton(L10n.tr("完成"), () -> shortcutPanel.setEditing(false));
        for (TextView btn : new TextView[]{addShortcutBtn, editShortcutBtn, resetShortcutBtn, doneShortcutBtn}) {
            btn.setTextSize(12);
            btn.setMinWidth(ui.dp(44));
            btn.setMinHeight(ui.dp(44));
            btn.setPadding(ui.dp(12), 0, ui.dp(12), 0);
            LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(44));
            lp.leftMargin = ui.dp(6);
            shortcutActionsBox.addView(btn, lp);
        }

        // 3. Custom bottom keybed for 快捷键 / 电脑键盘 tabs
        keys = ui.column();
        keys.setBackgroundColor(COLOR_KEYS_BG);
        keys.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(4));
        keys.setMotionEventSplittingEnabled(true);
        addView(keys, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        setBackgroundColor(COLOR_KEYS_BG);
        render();
    }
    private boolean dark() {
        // Remote desktop canvas is always dark; keep keyboard bar sleek dark-translucent so it blends naturally.
        return true;
    }
    boolean isComputer() { return computer; }

    private int foreground() { return dark() ? SessionControls.GLASS_TEXT_PRIMARY : 0xFF202124; }

    private TextView smallButton(String label, Runnable action) {
        TextView view = ui.action(label, foreground(), action);
        view.setFocusable(false);
        view.setFocusableInTouchMode(false);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setTextSize(12);
        view.setMinHeight(0);
        view.setSingleLine(true);
        view.setEllipsize(android.text.TextUtils.TruncateAt.END);
        view.setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, TypedValue.COMPLEX_UNIT_SP);
        view.setPadding(ui.dp(8), 0, ui.dp(8), 0);
        SessionControls.bindPressScale(view);
        view.setOnClickListener(v -> {
            feedback(v);
            action.run();
        });
        return view;
    }

    @SuppressLint("ClickableViewAccessibility")
    private TextView repeatableButton(String label, String contentDesc, Runnable stepAction) {
        TextView view = smallButton(label, stepAction);
        if (contentDesc != null && !contentDesc.isEmpty()) {
            view.setContentDescription(contentDesc);
        }
        view.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                stopRepeat();
                v.setPressed(true);
                SessionControls.animatePressScale(v, true);
                feedback(v);
                stepAction.run();
                Runnable tick = new Runnable() {
                    @Override public void run() {
                        if (!v.isAttachedToWindow() || !v.isPressed() || !opened) {
                            stopRepeat();
                            return;
                        }
                        stepAction.run();
                        repeatHandler.postDelayed(this, 55L);
                    }
                };
                activeRepeatTask = tick;
                repeatHandler.postDelayed(tick, 360L);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.setPressed(false);
                SessionControls.animatePressScale(v, false);
                stopRepeat();
                return true;
            }
            return false;
        });
        return view;
    }

    private void stopRepeat() {
        if (activeRepeatTask != null) {
            repeatHandler.removeCallbacks(activeRepeatTask);
            activeRepeatTask = null;
        }
    }

    private void feedback(View view) {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private void toggleRemoteIme() {
        clearAllModifiers();
        if ("macos".equals(hostPlatform)) {
            actions.chord(KeyCatalog.VK_SPACE, new int[]{KeyCatalog.VK_LCONTROL});
        } else {
            // Windows / Linux Chinese IME standard toggle: Ctrl+Space (universal) or Shift
            actions.chord(KeyCatalog.VK_SPACE, new int[]{KeyCatalog.VK_LCONTROL});
        }
    }

    private void sendLiteralText(String value) {
        if (value == null || value.isEmpty()) return;
        if (!computer && editor.isAccepting()) {
            editor.sendLiteralText(value);
            return;
        }
        actions.textEdit(0, value);
    }

    boolean isOpen() { return opened; }

    void setPlatform(String value) {
        hostPlatform = RemoteShortcuts.platform(value);
        shortcutPanel.platform(hostPlatform);
        layoutWidth = layoutHeight = 0;
        if (opened) render();
    }

    void setSafeHorizontalPadding(int leftPx, int rightPx) {
        int nextLeft = Math.max(0, leftPx);
        int nextRight = Math.max(0, rightPx);
        if (safeLeftPx == nextLeft && safeRightPx == nextRight) return;
        safeLeftPx = nextLeft;
        safeRightPx = nextRight;
        setPadding(safeLeftPx, 0, safeRightPx, 0);
        layoutWidth = layoutHeight = 0;
        if (opened) {
            renderKeysIfNeeded(Math.max(0, getMeasuredWidth() - safeLeftPx - safeRightPx));
            requestLayout();
        }
    }
    int bottomInset() { return opened && !computer ? imeHeight : 0; }

    private int sizeKey() {
        Configuration c = getResources().getConfiguration();
        return c.screenWidthDp * 10000 + c.screenHeightDp;
    }

    private int keyAreaHeight() {
        int height = heights.get(sizeKey(), 0);
        int parentHeight = getParent() instanceof View ? ((View) getParent()).getMeasuredHeight() : 0;
        if (height == 0) {
            Configuration c = getResources().getConfiguration();
            if (c.screenWidthDp > c.screenHeightDp) {
                int fallback = parentHeight > 0 ? parentHeight : getResources().getDisplayMetrics().heightPixels;
                height = Math.min(ui.dp(240), Math.max(ui.dp(172), Math.round(fallback * 0.54f)));
            } else {
                height = ui.dp(292);
            }
        }
        int available = parentHeight > 0 ? parentHeight - ui.dp(40) : height;
        return available > 0 ? Math.min(height, available) : height;
    }

    int preferredHeight() {
        if (!opened) return ui.dp(40);
        if (!computer) return ui.dp(40);
        return ui.dp(40) + keyAreaHeight();
    }

    private void resetImeTracking() {
        repeatHandler.removeCallbacks(autoCloseOnImeHide);
        imeSeenVisibleInOpenSession = false;
        imeOpenUptimeMs = SystemClock.uptimeMillis();
    }

    void toggle() {
        if (opened) close();
        else open();
    }

    void open() {
        stopRepeat();
        opened = true;
        activeTab = TAB_IME;
        computer = false;
        shortcutPanel.setEditing(false);
        clearAllModifiers();
        resetImeTracking();
        setVisibility(VISIBLE);
        layoutWidth = layoutHeight = 0;
        render();
        changed.run();
        editor.start();
        post(() -> {
            if (opened && !computer) editor.focusAndShowIme();
        });
        postDelayed(() -> {
            if (opened && !computer && !imeVisible) editor.focusAndShowIme();
        }, 80L);
    }
    boolean close() {
        stopRepeat();
        repeatHandler.removeCallbacks(autoCloseOnImeHide);
        imeSeenVisibleInOpenSession = false;
        shortcutPanel.close();
        clearAllModifiers();
        if (!opened) return false;
        opened = false;
        imeVisible = false;
        imeHeight = 0;
        lastInsetsHeight = -1;
        editor.stop();
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
        setVisibility(GONE);
        changed.run();
        return true;
    }

    void releaseLockedModifiers() {
        stopRepeat();
        repeatHandler.removeCallbacks(autoCloseOnImeHide);
        clearAllModifiers();
        if (opened) {
            layoutWidth = layoutHeight = 0;
            render();
        }
    }

    private void clearAllModifiers() {
        oneShotModifiers.clear();
        if (!lockedModifiers.isEmpty()) {
            for (int mod : lockedModifiers) {
                actions.keyHold(mod, false);
            }
            lockedModifiers.clear();
        }
    }
    void resetContext() {
        editor.finishInputContext();
    }

    private void selectSubPage(int subPage) {
        if (pcSubPage == subPage) return;
        stopRepeat();
        pcSubPage = subPage;
        layoutWidth = layoutHeight = 0;
        render();
    }

    private void selectTab(int nextTab) {
        if (!opened) return;
        stopRepeat();
        if (activeTab == nextTab) {
            if (nextTab == TAB_IME) {
                // Re-tapping 输入法 always re-focuses and pops up the system IME (fixes floating/dismissed IME!)
                computer = false;
                resetImeTracking();
                imeSeenVisibleInOpenSession = imeVisible;
                render();
                changed.run();
                editor.focusAndShowIme();
            }
            return;
        }

        boolean nextIsComputer = nextTab != TAB_IME;
        if (!computer && nextIsComputer) {
            editor.prepareShortcut();
        }

        clearAllModifiers();
        if (nextTab != TAB_SHORTCUTS) shortcutPanel.setEditing(false);
        activeTab = nextTab;
        computer = nextIsComputer;
        layoutWidth = layoutHeight = 0;

        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (computer) {
            repeatHandler.removeCallbacks(autoCloseOnImeHide);
            editor.pause();
            if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
            render();
            changed.run();
        } else {
            resetImeTracking();
            render();
            changed.run();
            editor.focusAndShowIme();
            postDelayed(() -> {
                if (opened && !computer) editor.focusAndShowIme();
            }, 60L);
        }
    }

    private void sendShortcut(RemoteShortcuts.Item item) {
        if (!opened) return;
        stopRepeat();
        if (!computer) editor.prepareShortcut();
        clearAllModifiers();
        if (item.service) {
            actions.secureAttention();
        } else if (item.lockScreen) {
            actions.lockWorkstation();
        } else {
            actions.chord(item.resolvedKey(hostPlatform), item.resolvedModifiers(hostPlatform));
        }
        if (!computer) {
            // Keep IME connection alive after tapping a quick shortcut pill
            editor.start();
        }
    }

    void updateInsets(int height, boolean visible, int navigation) {
        if (!opened) {
            navigationBottom = navigation;
            return;
        }
        if (visible) {
            imeSeenVisibleInOpenSession = true;
            imeOpenUptimeMs = android.os.SystemClock.uptimeMillis();
            repeatHandler.removeCallbacks(autoCloseOnImeHide);
        }
        int key = sizeKey();
        if (lastInsetsHeight == height && lastInsetsKey == key && imeVisible == visible && navigationBottom == navigation) {
            return;
        }
        lastInsetsHeight = height;
        lastInsetsKey = key;
        navigationBottom = navigation;
        imeHeight = Build.VERSION.SDK_INT >= 30 && visible ? Math.max(0, height) : 0;
        imeVisible = visible;
        if (visible && height > ui.dp(80)) {
            heights.put(sizeKey(), height);
        }
        if (!visible && !computer && imeSeenVisibleInOpenSession
                && (SystemClock.uptimeMillis() - imeOpenUptimeMs) > 350L) {
            // System IME hide arrow tapped: confirm !imeVisible once more before closing the whole panel.
            repeatHandler.removeCallbacks(autoCloseOnImeHide);
            repeatHandler.postDelayed(autoCloseOnImeHide, AUTO_CLOSE_IME_DELAY_MS);
        }
        renderKeysIfNeeded(getMeasuredWidth());
        changed.run();
    }

    private void render() {
        boolean isDark = dark();

        editor.applyTheme(isDark, ui);

        for (int i = 0; i < 3; i++) {
            boolean active = activeTab == i;
            mainTabs[i].setSelected(active);
            mainTabs[i].setTypeface(Typeface.create("sans-serif-medium", active ? Typeface.BOLD : Typeface.NORMAL));
            mainTabs[i].setTextColor(active ? COLOR_ACCENT_BLUE : COLOR_TAB_TEXT);
            mainTabs[i].setBackground(null);
            mainTabIndicators[i].setVisibility(active ? VISIBLE : INVISIBLE);
        }

        // Shortcut tab toolbar actions (rendered at the top of the keys area)
        boolean onShortcuts = computer && activeTab == TAB_SHORTCUTS;
        shortcutActionsBox.setVisibility(onShortcuts ? VISIBLE : GONE);
        if (onShortcuts) {
            boolean ed = shortcutPanel.isEditing();
            addShortcutBtn.setVisibility(ed ? GONE : VISIBLE);
            editShortcutBtn.setVisibility(ed ? GONE : VISIBLE);
            resetShortcutBtn.setVisibility(ed ? VISIBLE : GONE);
            doneShortcutBtn.setVisibility(ed ? VISIBLE : GONE);

            addShortcutBtn.setBackground(SessionControls.glassShape(
                    ui, SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE, 8));
            addShortcutBtn.setTextColor(foreground());
            editShortcutBtn.setBackground(SessionControls.glassShape(
                    ui, SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE, 8));
            editShortcutBtn.setTextColor(foreground());
            resetShortcutBtn.setBackground(SessionControls.glassShape(
                    ui, SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE, 8));
            resetShortcutBtn.setTextColor(foreground());
            doneShortcutBtn.setBackground(ui.background(COLOR_ACCENT_BLUE, 8));
            doneShortcutBtn.setTextColor(Color.WHITE);
        }

        keys.setVisibility(computer ? VISIBLE : GONE);
        layoutWidth = layoutHeight = 0;
        renderKeysIfNeeded(getMeasuredWidth());
        requestLayout();
    }

    private void styleSubPageButtons(TextView[] btns) {
        for (int i = 0; i < btns.length; i++) {
            boolean active = pcSubPage == i;
            btns[i].setTextColor(active ? SessionControls.GLASS_TEXT_PRIMARY : SessionControls.GLASS_TEXT_SECONDARY);
            btns[i].setTypeface(Typeface.create("sans-serif-medium", active ? Typeface.BOLD : Typeface.NORMAL));
            btns[i].setBackground(active
                    ? SessionControls.glassShape(ui, SessionControls.GLASS_SEGMENT_ACTIVE, SessionControls.GLASS_HAIRLINE_STRONG, 7)
                    : null);
        }
    }

    private void renderKeysIfNeeded(int width) {
        if (!computer) return;
        int height = keyAreaHeight();
        if (width <= 0) width = ui.dp(getResources().getConfiguration().screenWidthDp);
        if (layoutWidth == width && layoutHeight == height) return;
        layoutWidth = width;
        layoutHeight = height;
        stopRepeat();
        keys.removeAllViews();

        if (activeTab == TAB_SHORTCUTS) {
            keys.addView(shortcutActionsBox, new LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(44)));
            keys.addView(shortcutPanel.create(width), new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
            return;
        }

        boolean isDark = dark();
        // Symmetric 30dp sub-page strip styled as recessed groove segmented control.
        LinearLayout subBar = ui.row();
        subBar.setPadding(ui.dp(3), ui.dp(2), ui.dp(3), ui.dp(2));
        subBar.setBackground(SessionControls.glassShape(ui, SessionControls.GLASS_GROOVE, SessionControls.GLASS_HAIRLINE, 9));
        TextView[] localBtns = new TextView[4];
        for (int i = 0; i < 4; i++) {
            final int subIdx = i;
            TextView btn = smallButton(L10n.tr(SUBPAGE_TITLES[i]), () -> selectSubPage(subIdx));
            localBtns[i] = btn;
            LayoutParams lp = new LayoutParams(0, ui.dp(24), 1f);
            if (i > 0) lp.leftMargin = ui.dp(3);
            subBar.addView(btn, lp);
        }
        styleSubPageButtons(localBtns);
        LayoutParams subBarLp = new LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(30));
        subBarLp.setMargins(ui.dp(3), ui.dp(2), ui.dp(3), ui.dp(2));
        keys.addView(subBar, subBarLp);

        // Persistent Modifier Row: [组合键] | [中/英] | [Ctrl] | [Shift] | [Alt] | [Win]
        keys.addView(buildPersistentModifierRow(isDark),
                new LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(34)));

        LinearLayout bed = ui.column();
        bed.setMotionEventSplittingEnabled(true);
        keys.addView(bed, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        if (pcSubPage == SUBPAGE_MAIN) {
            buildMainQwertyPage(bed);
        } else if (pcSubPage == SUBPAGE_FUNC_SYM) {
            buildFunctionSymbolPage(bed, width >= ui.dp(520));
        } else if (pcSubPage == SUBPAGE_CN_PUNCT) {
            buildChinesePunctuationPage(bed);
        } else {
            buildNumpadPage(bed);
        }
    }

    private LinearLayout buildPersistentModifierRow(boolean isDark) {
        LinearLayout row = ui.row();
        row.setPadding(ui.dp(2), ui.dp(1), ui.dp(2), ui.dp(2));

        TextView stickyBtn = smallButton(L10n.tr("组合键"), () -> {
            stickyComboMode = !stickyComboMode;
            if (!stickyComboMode) {
                for (int mod : lockedModifiers) actions.keyHold(mod, false);
                lockedModifiers.clear();
            } else if (!oneShotModifiers.isEmpty()) {
                for (int mod : oneShotModifiers) {
                    if (lockedModifiers.add(mod)) actions.keyHold(mod, true);
                }
                oneShotModifiers.clear();
            }
            layoutWidth = layoutHeight = 0;
            render();
        });
        stickyBtn.setTextSize(11);
        stickyBtn.setPadding(ui.dp(7), 0, ui.dp(7), 0);
        stickyBtn.setBackground(stickyComboMode
                ? SessionControls.glassShape(ui, SessionControls.GLASS_ACCENT_SOFT, SessionControls.GLASS_ACCENT_STROKE, 7)
                : SessionControls.glassShape(ui, COLOR_KEY_FUNCTION, SessionControls.GLASS_HAIRLINE, 7));
        stickyBtn.setTextColor(stickyComboMode ? COLOR_ACCENT_BLUE : foreground());
        LayoutParams stickyLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT);
        stickyLp.setMargins(ui.dp(2), ui.dp(1), ui.dp(2), ui.dp(1));
        row.addView(stickyBtn, stickyLp);

        TextView langBtn = smallButton(L10n.tr("中/英"), this::toggleRemoteIme);
        langBtn.setTextSize(11);
        langBtn.setPadding(ui.dp(7), 0, ui.dp(7), 0);
        langBtn.setBackground(SessionControls.glassShape(ui, COLOR_KEY_FUNCTION, SessionControls.GLASS_HAIRLINE, 7));
        langBtn.setTextColor(foreground());
        LayoutParams langLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT);
        langLp.setMargins(ui.dp(2), ui.dp(1), ui.dp(2), ui.dp(1));
        row.addView(langBtn, langLp);

        int[] modCodes = {
                KeyCatalog.VK_LCONTROL,
                KeyCatalog.VK_LSHIFT,
                KeyCatalog.VK_LMENU,
                KeyCatalog.VK_LWIN
        };
        for (int modCode : modCodes) {
            boolean active = isModifierActive(modCode);
            TextView modBtn = smallButton(KeyCatalog.modifierName(modCode, hostPlatform), () -> toggleModifier(modCode));
            modBtn.setTextSize(12);
            modBtn.setBackground(active
                    ? SessionControls.glassShape(ui, SessionControls.GLASS_ACCENT_SOFT, SessionControls.GLASS_ACCENT_STROKE, 7)
                    : SessionControls.glassShape(ui, COLOR_KEY_NORMAL, SessionControls.GLASS_HAIRLINE, 7));
            modBtn.setTextColor(active ? COLOR_ACCENT_BLUE : foreground());
            LayoutParams lp = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
            lp.setMargins(ui.dp(2), ui.dp(1), ui.dp(2), ui.dp(1));
            row.addView(modBtn, lp);
        }
        return row;
    }

    private boolean isModifierActive(int modCode) {
        return stickyComboMode ? lockedModifiers.contains(modCode) : oneShotModifiers.contains(modCode);
    }

    private void toggleModifier(int modCode) {
        if (stickyComboMode) {
            if (lockedModifiers.remove(modCode)) {
                actions.keyHold(modCode, false);
            } else {
                lockedModifiers.add(modCode);
                actions.keyHold(modCode, true);
            }
        } else {
            if (!oneShotModifiers.add(modCode)) {
                oneShotModifiers.remove(modCode);
            }
        }
        layoutWidth = layoutHeight = 0;
        render();
    }

    private void fireKey(int vkCode) {
        if (stickyComboMode) {
            actions.key(vkCode);
        } else if (!oneShotModifiers.isEmpty()) {
            int[] mods = oneShotModifiers.stream().mapToInt(Integer::intValue).toArray();
            oneShotModifiers.clear();
            actions.chord(vkCode, mods);
            layoutWidth = layoutHeight = 0;
            render();
        } else {
            actions.key(vkCode);
        }
    }

    private static boolean isRepeatableVk(int vk) {
        return vk == KeyCatalog.VK_BACK || vk == KeyCatalog.VK_DELETE
                || vk == KeyCatalog.VK_LEFT || vk == KeyCatalog.VK_UP
                || vk == KeyCatalog.VK_DOWN || vk == KeyCatalog.VK_RIGHT
                || vk == KeyCatalog.VK_SPACE;
    }

    private static final class KeySpec {
        final String label;
        final String shiftedLabel;
        final int vk;
        final String literalText;
        final float weight;
        final boolean special;

        KeySpec(String label, String shiftedLabel, int vk, String literalText, float weight, boolean special) {
            this.label = label;
            this.shiftedLabel = shiftedLabel;
            this.vk = vk;
            this.literalText = literalText;
            this.weight = weight;
            this.special = special;
        }

        static KeySpec ch(String plain, String shifted, int vk) {
            return new KeySpec(plain, shifted, vk, null, 1f, false);
        }

        static KeySpec fn(String label, int vk, float weight) {
            return new KeySpec(label, label, vk, null, weight, true);
        }

        static KeySpec txt(String label, String text, float weight) {
            return new KeySpec(label, label, 0, text, weight, false);
        }
    }

    private void buildMainQwertyPage(LinearLayout bed) {
        String digits = "1234567890";
        String digitsShift = "!@#$%^&*()";
        KeySpec[] r1 = new KeySpec[11];
        for (int i = 0; i < 10; i++) {
            r1[i] = KeySpec.ch(digits.substring(i, i + 1), digitsShift.substring(i, i + 1), '0' + (i == 9 ? 0 : i + 1));
        }
        r1[10] = KeySpec.fn("⌫", KeyCatalog.VK_BACK, 1.3f);

        KeySpec[] r2 = rowLetters("qwertyuiop");

        String rowA = "asdfghjkl";
        KeySpec[] r3 = new KeySpec[10];
        for (int i = 0; i < 9; i++) {
            String s = rowA.substring(i, i + 1);
            r3[i] = KeySpec.ch(s, s.toUpperCase(java.util.Locale.ROOT), Character.toUpperCase(rowA.charAt(i)));
        }
        r3[9] = KeySpec.fn("Enter", KeyCatalog.VK_RETURN, 1.5f);

        KeySpec[] r4 = new KeySpec[]{
                KeySpec.ch("z", "Z", 'Z'),
                KeySpec.ch("x", "X", 'X'),
                KeySpec.ch("c", "C", 'C'),
                KeySpec.ch("v", "V", 'V'),
                KeySpec.ch("b", "B", 'B'),
                KeySpec.ch("n", "N", 'N'),
                KeySpec.ch("m", "M", 'M'),
                KeySpec.ch(",", "<", KeyCatalog.VK_OEM_COMMA),
                KeySpec.ch(".", ">", KeyCatalog.VK_OEM_PERIOD),
                KeySpec.ch("/", "?", KeyCatalog.VK_OEM_2)
        };

        KeySpec[] r5 = new KeySpec[]{
                KeySpec.fn("Esc", KeyCatalog.VK_ESCAPE, 1.1f),
                KeySpec.fn("Tab", KeyCatalog.VK_TAB, 1.1f),
                KeySpec.fn(L10n.tr("空格"), KeyCatalog.VK_SPACE, 3.4f),
                KeySpec.fn("←", KeyCatalog.VK_LEFT, 1f),
                KeySpec.fn("↑", KeyCatalog.VK_UP, 1f),
                KeySpec.fn("↓", KeyCatalog.VK_DOWN, 1f),
                KeySpec.fn("→", KeyCatalog.VK_RIGHT, 1f)
        };

        for (KeySpec[] r : new KeySpec[][]{r1, r2, r3, r4, r5}) {
            bed.addView(buildSpecRow(r), new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        }
    }

    private KeySpec[] rowLetters(String chars) {
        KeySpec[] out = new KeySpec[chars.length()];
        for (int i = 0; i < chars.length(); i++) {
            String s = chars.substring(i, i + 1);
            out[i] = KeySpec.ch(s, s.toUpperCase(java.util.Locale.ROOT), Character.toUpperCase(chars.charAt(i)));
        }
        return out;
    }

    private void buildFunctionSymbolPage(LinearLayout bed, boolean wideFKeys) {
        if (wideFKeys) {
            KeySpec[] fRow = new KeySpec[12];
            for (int i = 0; i < 12; i++) fRow[i] = KeySpec.fn("F" + (i + 1), KeyCatalog.VK_F1 + i, 1f);
            bed.addView(buildSpecRow(fRow), new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            KeySpec[] f1 = new KeySpec[6];
            KeySpec[] f2 = new KeySpec[6];
            for (int i = 0; i < 6; i++) {
                f1[i] = KeySpec.fn("F" + (i + 1), KeyCatalog.VK_F1 + i, 1f);
                f2[i] = KeySpec.fn("F" + (i + 7), KeyCatalog.VK_F1 + i + 6, 1f);
            }
            bed.addView(buildSpecRow(f1), new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
            bed.addView(buildSpecRow(f2), new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        }

        KeySpec[] symRow = new KeySpec[]{
                KeySpec.ch("`", "~", KeyCatalog.VK_OEM_3),
                KeySpec.ch("-", "_", KeyCatalog.VK_OEM_MINUS),
                KeySpec.ch("=", "+", KeyCatalog.VK_OEM_PLUS),
                KeySpec.ch("[", "{", KeyCatalog.VK_OEM_4),
                KeySpec.ch("]", "}", KeyCatalog.VK_OEM_6),
                KeySpec.ch("\\", "|", KeyCatalog.VK_OEM_5),
                KeySpec.ch(";", ":", KeyCatalog.VK_OEM_1),
                KeySpec.ch("'", "\"", KeyCatalog.VK_OEM_7),
                KeySpec.ch(",", "<", KeyCatalog.VK_OEM_COMMA),
                KeySpec.ch(".", ">", KeyCatalog.VK_OEM_PERIOD),
                KeySpec.ch("/", "?", KeyCatalog.VK_OEM_2)
        };
        bed.addView(buildSpecRow(symRow), new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        KeySpec[] navRow1 = new KeySpec[]{
                KeySpec.fn("Esc", KeyCatalog.VK_ESCAPE, 1f),
                KeySpec.fn("Tab", KeyCatalog.VK_TAB, 1f),
                KeySpec.fn("PrtScr", KeyCatalog.VK_SNAPSHOT, 1.15f),
                KeySpec.fn("ScrLk", KeyCatalog.VK_SCROLL, 1.1f),
                KeySpec.fn("Pause", KeyCatalog.VK_PAUSE, 1.1f),
                KeySpec.fn("Ins", KeyCatalog.VK_INSERT, 1f),
                KeySpec.fn("Home", KeyCatalog.VK_HOME, 1.05f),
                KeySpec.fn("PgUp", KeyCatalog.VK_PRIOR, 1.1f)
        };
        bed.addView(buildSpecRow(navRow1), new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        KeySpec[] navRow2 = new KeySpec[]{
                KeySpec.fn("Caps", KeyCatalog.VK_CAPITAL, 1.1f),
                KeySpec.fn("Del", KeyCatalog.VK_DELETE, 1f),
                KeySpec.fn("End", KeyCatalog.VK_END, 1f),
                KeySpec.fn("PgDn", KeyCatalog.VK_NEXT, 1.1f),
                KeySpec.fn("←", KeyCatalog.VK_LEFT, 1f),
                KeySpec.fn("↑", KeyCatalog.VK_UP, 1f),
                KeySpec.fn("↓", KeyCatalog.VK_DOWN, 1f),
                KeySpec.fn("→", KeyCatalog.VK_RIGHT, 1f),
                KeySpec.fn("⌫", KeyCatalog.VK_BACK, 1.05f),
                KeySpec.fn("Enter", KeyCatalog.VK_RETURN, 1.2f)
        };
        bed.addView(buildSpecRow(navRow2), new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void buildChinesePunctuationPage(LinearLayout bed) {
        KeySpec[][] rows = new KeySpec[][]{
                {
                        KeySpec.txt("，", "，", 1f),
                        KeySpec.txt("。", "。", 1f),
                        KeySpec.txt("？", "？", 1f),
                        KeySpec.txt("！", "！", 1f),
                        KeySpec.txt("、", "、", 1f),
                        KeySpec.txt("：", "：", 1f),
                        KeySpec.txt("；", "；", 1f),
                        KeySpec.fn("⌫", KeyCatalog.VK_BACK, 1.25f)
                },
                {
                        KeySpec.txt("“", "“", 1f),
                        KeySpec.txt("”", "”", 1f),
                        KeySpec.txt("‘", "‘", 1f),
                        KeySpec.txt("’", "’", 1f),
                        KeySpec.txt("（", "（", 1f),
                        KeySpec.txt("）", "）", 1f),
                        KeySpec.txt("【", "【", 1f),
                        KeySpec.txt("】", "】", 1f)
                },
                {
                        KeySpec.txt("《", "《", 1f),
                        KeySpec.txt("》", "》", 1f),
                        KeySpec.txt("——", "——", 1.15f),
                        KeySpec.txt("……", "……", 1.15f),
                        KeySpec.txt("·", "·", 1f),
                        KeySpec.txt("￥", "￥", 1f),
                        KeySpec.txt("～", "～", 1f),
                        KeySpec.fn("Enter", KeyCatalog.VK_RETURN, 1.35f)
                },
                {
                        KeySpec.fn(L10n.tr("切至中文打字"), -99, 2.0f),
                        KeySpec.fn(L10n.tr("空格"), KeyCatalog.VK_SPACE, 2.4f),
                        KeySpec.fn("←", KeyCatalog.VK_LEFT, 1f),
                        KeySpec.fn("↑", KeyCatalog.VK_UP, 1f),
                        KeySpec.fn("↓", KeyCatalog.VK_DOWN, 1f),
                        KeySpec.fn("→", KeyCatalog.VK_RIGHT, 1f)
                }
        };
        for (KeySpec[] r : rows) {
            bed.addView(buildSpecRow(r), new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        }
    }

    private void buildNumpadPage(LinearLayout bed) {
        KeySpec[][] rows = new KeySpec[][]{
                {
                        KeySpec.fn("NumLk", KeyCatalog.VK_NUMLOCK, 1f),
                        KeySpec.fn("/", KeyCatalog.VK_DIVIDE, 1f),
                        KeySpec.fn("*", KeyCatalog.VK_MULTIPLY, 1f),
                        KeySpec.fn("-", KeyCatalog.VK_SUBTRACT, 1f)
                },
                {
                        KeySpec.ch("7", "7", KeyCatalog.VK_NUMPAD0 + 7),
                        KeySpec.ch("8", "8", KeyCatalog.VK_NUMPAD0 + 8),
                        KeySpec.ch("9", "9", KeyCatalog.VK_NUMPAD0 + 9),
                        KeySpec.fn("+", KeyCatalog.VK_ADD, 1f)
                },
                {
                        KeySpec.ch("4", "4", KeyCatalog.VK_NUMPAD0 + 4),
                        KeySpec.ch("5", "5", KeyCatalog.VK_NUMPAD0 + 5),
                        KeySpec.ch("6", "6", KeyCatalog.VK_NUMPAD0 + 6),
                        KeySpec.fn("⌫", KeyCatalog.VK_BACK, 1f)
                },
                {
                        KeySpec.ch("1", "1", KeyCatalog.VK_NUMPAD0 + 1),
                        KeySpec.ch("2", "2", KeyCatalog.VK_NUMPAD0 + 2),
                        KeySpec.ch("3", "3", KeyCatalog.VK_NUMPAD0 + 3),
                        KeySpec.fn("Enter", KeyCatalog.VK_RETURN, 1f)
                },
                {
                        new KeySpec("0", "0", KeyCatalog.VK_NUMPAD0, null, 2f, false),
                        KeySpec.fn(".", KeyCatalog.VK_DECIMAL, 1f),
                        KeySpec.fn(L10n.tr("空格"), KeyCatalog.VK_SPACE, 1f)
                }
        };
        for (KeySpec[] r : rows) {
            bed.addView(buildSpecRow(r), new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        }
    }

    private LinearLayout buildSpecRow(KeySpec[] specs) {
        LinearLayout line = ui.row();
        line.setGravity(Gravity.CENTER);
        boolean shiftActive = isModifierActive(KeyCatalog.VK_LSHIFT);

        for (KeySpec spec : specs) {
            String shown = shiftActive ? spec.shiftedLabel : spec.label;
            Runnable action;
            if (spec.vk == -99) {
                action = () -> selectTab(TAB_IME);
            } else if (spec.literalText != null) {
                action = () -> sendLiteralText(spec.literalText);
            } else {
                action = () -> fireKey(spec.vk);
            }

            TextView key = (spec.literalText == null && isRepeatableVk(spec.vk))
                    ? repeatableButton(shown, "⌫".equals(shown) ? L10n.tr("退格") : shown, action)
                    : smallButton(shown, action);
            key.setPadding(ui.dp(2), 0, ui.dp(2), 0);
            key.setSingleLine(true);
            key.setGravity(Gravity.CENTER);
            key.setFontFeatureSettings("tnum");
            if (shown.length() > 1) {
                key.setTextSize(11);
                key.setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, TypedValue.COMPLEX_UNIT_SP);
            } else {
                key.setTextSize(16);
                key.setAutoSizeTextTypeUniformWithConfiguration(10, 16, 1, TypedValue.COMPLEX_UNIT_SP);
            }
            if ("⌫".equals(shown)) key.setContentDescription(L10n.tr("退格"));

            int normalColor = spec.vk == -99 ? COLOR_ACCENT_BLUE
                    : spec.special ? COLOR_KEY_FUNCTION
                    : COLOR_KEY_NORMAL;
            if (spec.vk == -99) key.setTextColor(Color.WHITE);
            int pressedColor = SessionControls.GLASS_CONTROL_PRESSED;
            StateListDrawable bg = new StateListDrawable();
            bg.addState(new int[]{android.R.attr.state_pressed},
                    SessionControls.glassShape(ui, pressedColor, SessionControls.GLASS_HAIRLINE_STRONG, 7));
            bg.addState(new int[]{},
                    SessionControls.glassShape(ui, normalColor,
                            spec.vk == -99 ? Color.TRANSPARENT : SessionControls.GLASS_HAIRLINE, 7));
            key.setBackground(bg);

            LayoutParams lp = new LayoutParams(0, LayoutParams.MATCH_PARENT, spec.weight);
            lp.setMargins(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(2));
            line.addView(key, lp);
        }
        return line;
    }
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        renderKeysIfNeeded(MeasureSpec.getSize(widthSpec));
        super.onMeasure(widthSpec, heightSpec);
    }
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw || h != oldh) {
            // Rotation/re-layout can briefly report the IME hidden; cancel any pending auto-close.
            repeatHandler.removeCallbacks(autoCloseOnImeHide);
        }
    }
    @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) {
            stopRepeat();
            releaseLockedModifiers();
        }
    }

    @Override protected void onDetachedFromWindow() {
        repeatHandler.removeCallbacks(autoCloseOnImeHide);
        close();
        super.onDetachedFromWindow();
    }
}
