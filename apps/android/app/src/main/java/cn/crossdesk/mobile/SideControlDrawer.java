package cn.crossdesk.mobile;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * 从右侧滑出的侧边控制抽屉（深色玻璃）。
 * 顶部一行 4 个高频磁贴，其后按「显示 / 输入 / 按键映射 / 会话」分组，
 * 底部为独立危险按钮「退出远控」；所有弹窗统一使用深色玻璃样式。
 */
@SuppressLint("ViewConstructor")
final class SideControlDrawer extends LinearLayout {
    interface Host {
        void closeDrawer();
        void openKeymapEditor();
        void onKeymapChanged();
        void toggleVirtualMouse();
        void setVirtualMouseVisible(boolean visible);
        boolean isVirtualMouseVisible();
        void openFilePanel(String page);
        int fileCount();
        java.io.File singleSaveableFile();
        boolean clipboardSyncEnabled();
        void toggleKeyboard();
        // 按键方案同步进行中时，抽屉内的上传/拉取按钮需要置灰防重入。
        boolean keymapSyncBusy();
    }

    private static final int SURFACE_BG = SessionControls.GLASS_SURFACE_92;
    private static final int CARD_BG = SessionControls.GLASS_CARD;
    private static final int CARD_BORDER = SessionControls.GLASS_HAIRLINE;
    private static final int TEXT_PRIMARY = SessionControls.GLASS_TEXT_PRIMARY;
    private static final int TEXT_SECONDARY = SessionControls.GLASS_TEXT_SECONDARY;

    private final MobileUi ui;
    private final FloatingKeymapStore keymapStore;
    private final SharedPreferences mousePrefs;
    private final SessionControls.Actions actions;
    private final Host host;

    private String page = "main";
    private String platform = "windows";
    private boolean muted;
    private boolean relative = true;
    private boolean secureAttentionVisible;
    private RemoteVideoSettings settings = new RemoteVideoSettings(1);
    private RemoteDisplayResolutions resolutions = new RemoteDisplayResolutions();
    private int resolutionDisplay;
    private MobileUi.GlassDialog modalDialog;
    private RemotePrivacyScreen privacy = new RemotePrivacyScreen();
    private RemoteNetworkStatistics.Snapshot network = new RemoteNetworkStatistics().snapshot(0);
    private String transferStatus = "";
    private boolean hasReceivedFile;

    private final LinearLayout headerRow;
    private final ScrollView scroll;
    private final View topScrollFade, bottomScrollFade;
    private final LinearLayout body;
    private final View footerDivider;
    private final LinearLayout footerRow;

    // Live sub-page refs
    private TextView videoFeedback, resolutionLabel, resolutionFeedback;
    private View resolutionRow;
    private final List<VideoSegmentRow> videoRows = new ArrayList<>();
    private TextView privacyFeedbackLabel, privacyValueLabel;
    private View privacyRowView;
    private TextView transferStatusLabel, saveReceivedBtn;
    private TextView[][] trafficCells;
    private LinearLayout[] trafficRows;
    private TextView[] networkDetails;
    private MobileUi.Icon modeChevron;
    private boolean endpointsExpanded;
    private View encryptionLock, encryptionOpen;
    private static final int CONNECTION_MODE = 4, LOCAL_ENDPOINT = 5, REMOTE_ENDPOINT = 6, ENCRYPTION = 7;

    SideControlDrawer(Context context, MobileUi ui, FloatingKeymapStore keymapStore,
                      SharedPreferences mousePrefs, SessionControls.Actions actions, Host host) {
        super(context);
        this.ui = ui;
        this.keymapStore = keymapStore;
        this.mousePrefs = mousePrefs;
        this.actions = actions;
        this.host = host;

        setOrientation(VERTICAL);
        setBackground(SessionControls.glassShape(ui, SURFACE_BG, Color.TRANSPARENT, 18));
        setForeground(SessionControls.glassShape(ui, Color.TRANSPARENT, CARD_BORDER, 18));
        MobileUi.clipRounded(this, ui.dp(18));
        setClickable(true);
        setElevation(ui.dp(18));

        headerRow = ui.row();
        headerRow.setPadding(ui.dp(16), ui.dp(6), ui.dp(10), ui.dp(6));
        addView(headerRow, new LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(54)));

        View headerDivider = new View(context);
        headerDivider.setBackgroundColor(CARD_BORDER);
        addView(headerDivider, new LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(0.5f))));

        FrameLayout scrollWrap = new FrameLayout(context);
        scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipChildren(true);
        scroll.setClipToPadding(true);
        body = ui.column();
        body.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(12));
        scroll.addView(body, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        scrollWrap.addView(scroll, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        int fadeClear = SURFACE_BG & 0x00FFFFFF;
        topScrollFade = new View(context);
        topScrollFade.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{SURFACE_BG, fadeClear}));
        topScrollFade.setClickable(false);
        topScrollFade.setFocusable(false);
        topScrollFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        topScrollFade.setVisibility(GONE);
        scrollWrap.addView(topScrollFade, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, ui.dp(10), Gravity.TOP));

        bottomScrollFade = new View(context);
        bottomScrollFade.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP, new int[]{SURFACE_BG, fadeClear}));
        bottomScrollFade.setClickable(false);
        bottomScrollFade.setFocusable(false);
        bottomScrollFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        bottomScrollFade.setVisibility(GONE);
        scrollWrap.addView(bottomScrollFade, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, ui.dp(10), Gravity.BOTTOM));

        scroll.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> updateScrollFades());
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> scroll.post(this::updateScrollFades));
        body.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> scroll.post(this::updateScrollFades));
        addView(scrollWrap, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        footerDivider = new View(context);
        footerDivider.setBackgroundColor(CARD_BORDER);
        addView(footerDivider, new LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(0.5f))));

        footerRow = ui.column();
        footerRow.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10));
        TextView exitBtn = ui.action(L10n.tr("退出远控"), SessionControls.GLASS_RED, this::confirmExitSession);
        exitBtn.setTextSize(15);
        exitBtn.setMinHeight(ui.dp(44));
        exitBtn.setSingleLine(true);
        exitBtn.setEllipsize(TextUtils.TruncateAt.END);
        exitBtn.setBackground(SessionControls.glassShape(ui, SessionControls.GLASS_RED_SOFT,
                SessionControls.GLASS_RED_STROKE, 12));
        SessionControls.bindPressScale(exitBtn);
        footerRow.addView(exitBtn, new LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(44)));
        addView(footerRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        rebuild();
    }

    boolean handleBack() {
        if (!"main".equals(page)) {
            openSubPage("main");
            return true;
        }
        return false;
    }

    void resetToMain() {
        if (!"main".equals(page)) openSubPage("main");
        else rebuild();
    }

    void closeDialogs() {
        if (modalDialog != null) {
            modalDialog.dismiss();
            modalDialog = null;
        }
    }

    void setPlatform(String value) {
        platform = value == null ? "" : value;
        boolean nextSas = "windows".equals(platform);
        if (secureAttentionVisible != nextSas) {
            secureAttentionVisible = nextSas;
            if ("main".equals(page)) rebuild();
        }
    }

    void setMuted(boolean value) {
        muted = value;
        if ("main".equals(page)) rebuild();
    }

    void setRelative(boolean value) {
        relative = value;
        if ("main".equals(page)) rebuild();
    }

    void setVideoSettings(RemoteVideoSettings value) {
        settings = value;
        renderVideoSubPage();
    }

    void setDisplayResolutions(RemoteDisplayResolutions value, int display) {
        resolutions = value;
        resolutionDisplay = display;
        renderResolutions();
    }

    void setPrivacy(RemotePrivacyScreen value) {
        boolean wasAvail = privacy.desktopAvailable();
        privacy = value;
        if ("main".equals(page) && wasAvail != privacy.desktopAvailable()) {
            rebuild();
        } else {
            renderPrivacy();
        }
    }

    void setFileStatus(String status, boolean received) {
        transferStatus = status == null ? "" : status;
        hasReceivedFile = received;
        renderFileStatus();
    }

    void setNetwork(RemoteNetworkStatistics.Snapshot value) {
        network = value;
        renderNetworkSubPage();
    }

    void refreshState() {
        if ("main".equals(page)) rebuild();
    }

    private void openSubPage(String next) {
        closeDialogs();
        page = next;
        rebuild();
        scroll.scrollTo(0, 0);
    }

    private void clearRefs() {
        videoFeedback = resolutionLabel = resolutionFeedback = null;
        resolutionRow = null;
        videoRows.clear();
        privacyFeedbackLabel = privacyValueLabel = null;
        privacyRowView = null;
        transferStatusLabel = saveReceivedBtn = null;
        trafficCells = null;
        trafficRows = null;
        networkDetails = null;
        modeChevron = null;
        encryptionLock = encryptionOpen = null;
    }

    private void rebuild() {
        clearRefs();
        headerRow.removeAllViews();
        body.removeAllViews();

        if (!"main".equals(page)) {
            FrameLayout backBtn = iconCircle("back", L10n.tr("返回"), () -> openSubPage("main"));
            headerRow.addView(backBtn, ui.size(44, 44));
            View sp = new View(getContext());
            headerRow.addView(sp, ui.size(4, 1));
        } else {
            View dot = new View(getContext());
            dot.setBackground(ui.background(SessionControls.GLASS_GREEN, 3));
            LinearLayout.LayoutParams dotLp = ui.size(6, 6);
            dotLp.rightMargin = ui.dp(8);
            headerRow.addView(dot, dotLp);
        }

        String headerTitle = "main".equals(page) ? L10n.tr("远控操作")
                : "video".equals(page) ? L10n.tr("画面设置") : L10n.tr("网络状态");
        TextView titleTv = darkText(headerTitle, 15, true, TEXT_PRIMARY);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        headerRow.addView(titleTv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        if ("main".equals(page)) {
            TextView versionBadge = darkText("v" + BuildConfig.VERSION_NAME, 11, false, TEXT_SECONDARY);
            versionBadge.setFontFeatureSettings("tnum");
            versionBadge.setSingleLine(true);
            versionBadge.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
            versionBadge.setBackground(SessionControls.glassShape(ui, SessionControls.GLASS_CONTROL, CARD_BORDER, 9));
            LayoutParams verLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            verLp.leftMargin = ui.dp(8);
            verLp.rightMargin = ui.dp(6);
            headerRow.addView(versionBadge, verLp);
        }

        FrameLayout closeBtn = iconCircle("close", L10n.tr("关闭"), host::closeDrawer);
        headerRow.addView(closeBtn, ui.size(44, 44));

        int footerVis = "main".equals(page) ? VISIBLE : GONE;
        footerDivider.setVisibility(footerVis);
        footerRow.setVisibility(footerVis);
        body.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp("main".equals(page) ? 12 : 18));

        if ("main".equals(page)) {
            buildMainPage();
        } else if ("video".equals(page)) {
            buildVideoPage();
        } else {
            buildNetworkPage();
        }
        scroll.post(this::updateScrollFades);
    }

    private void updateScrollFades() {
        topScrollFade.setVisibility(scroll.canScrollVertically(-1) ? VISIBLE : GONE);
        bottomScrollFade.setVisibility(scroll.canScrollVertically(1) ? VISIBLE : GONE);
    }

    private void buildMainPage() {
        // 1. 顶部固定一行 4 个高频磁贴：键盘 / 画面 / 剪贴板 / 虚拟鼠标
        LinearLayout tiles = ui.row();
        tiles.addView(quickTile("keyboard", L10n.tr("键盘"), false, false, host::toggleKeyboard), tileLp(0));
        tiles.addView(quickTile("sliders", L10n.tr("画面"), false, false, () -> openSubPage("video")), tileLp(6));
        tiles.addView(quickTile("clipboard", L10n.tr("剪贴板"), false, false, () -> {
            host.closeDrawer();
            actions.clipboard();
        }), tileLp(6));
        tiles.addView(quickTile("mouse", L10n.tr("虚拟鼠标"), host.isVirtualMouseVisible(), false, () -> {
            host.toggleVirtualMouse();
            rebuild();
        }), tileLp(6));
        body.addView(tiles);

        // 2. 显示
        ui.gap(body, 14);
        sectionTitle(L10n.tr("显示"));
        LinearLayout displayCard = cardBox();
        drawerRow(displayCard, "display", L10n.tr("切换显示器"), "", () -> {
            host.closeDrawer();
            actions.display();
        });
        cardDivider(displayCard);
        drawerRow(displayCard, "sliders", L10n.tr("画面设置"), "", () -> openSubPage("video"));
        cardDivider(displayCard);
        drawerRow(displayCard, "rotate", L10n.tr("旋转") + "·" + actions.orientationLabel(),
                actions.isOrientationLocked() ? L10n.tr("已锁定") : "", () -> {
                    actions.cycleOrientation();
                    rebuild();
                });
        cardDivider(displayCard);
        drawerRow(displayCard, "eye", L10n.tr("仅观看"), actions.isViewOnly() ? L10n.tr("已开启") : L10n.tr("已关闭"), () -> {
            actions.toggleViewOnly();
            rebuild();
        });
        body.addView(displayCard);

        // 3. 输入：触控模式分段 + 指针灵敏度/加速/自然滚动 + 悬浮虚拟鼠标（唯一入口）
        ui.gap(body, 14);
        sectionTitle(L10n.tr("输入"));
        LinearLayout inputCard = cardBox();
        LinearLayout segWrap = ui.column();
        segWrap.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        segWrap.addView(darkSegments(
                new String[]{L10n.tr("屏幕触控"), L10n.tr("鼠标指针")},
                relative ? 1 : 0,
                true,
                idx -> actions.setRelativeMouse(idx == 1)));
        TextView gestureHint = darkText(
                L10n.tr(relative
                        ? "单指滑动移指针 · 轻触左键 · 双击不松手拖拽 · 双指轻触右键 · 双指滑动滚轮"
                        : "点按直达点击 · 单指滑动拖拽 · 长按/双指轻触右键 · 双指捏合缩放"),
                11, false, TEXT_SECONDARY);
        gestureHint.setLineSpacing(ui.dp(2), 1f);
        gestureHint.setPadding(ui.dp(4), ui.dp(7), ui.dp(4), ui.dp(1));
        segWrap.addView(gestureHint);
        inputCard.addView(segWrap);
        appendMouseControlsToCard(inputCard, true);
        body.addView(inputCard);

        // 4. 按键映射
        ui.gap(body, 14);
        sectionTitle(L10n.tr("按键映射"));
        LinearLayout keymapCard = cardBox();
        drawerSwitchRow(keymapCard, L10n.tr("启用按键映射"), keymapStore.isEnabled(), checked -> {
            keymapStore.setEnabled(checked);
            host.onKeymapChanged();
        });
        cardDivider(keymapCard);
        drawerRow(keymapCard, "keymap", L10n.tr("切换操控方案"),
                keymapStore.activeProfile().name, this::showProfileManagerDialog);
        cardDivider(keymapCard);
        drawerRow(keymapCard, "edit", L10n.tr("编辑当前方案"), "", () -> {
            host.closeDrawer();
            host.openKeymapEditor();
        });
        boolean syncBusy = host.keymapSyncBusy();
        cardDivider(keymapCard);
        drawerRow(keymapCard, "keymap", L10n.tr("上传到电脑中转"),
                syncBusy ? L10n.tr("同步中…") : L10n.tr("同步到其他设备"),
                () -> actions.uploadKeymapToComputer(), !syncBusy);
        cardDivider(keymapCard);
        drawerRow(keymapCard, "edit", L10n.tr("从电脑拉取方案"),
                syncBusy ? L10n.tr("同步中…") : L10n.tr("手机/iPad 互传"),
                () -> actions.fetchKeymapFromComputer(), !syncBusy);
        body.addView(keymapCard);

        // 5. 会话
        ui.gap(body, 14);
        sectionTitle(L10n.tr("会话"));
        LinearLayout sessionCard = cardBox();
        int filesCount = host.fileCount();
        drawerRow(sessionCard, "folder", L10n.tr("文件传输"),
                filesCount > 0 ? filesCount + " " + L10n.tr("项") : L10n.tr("发送 / 列表"), () -> {
            host.closeDrawer();
            host.openFilePanel("files");
        });
        if (!actions.isViewOnly()) {
            cardDivider(sessionCard);
            drawerRow(sessionCard, "drive", L10n.tr("浏览远端文件"), L10n.tr("下载电脑文件"), () -> {
                host.closeDrawer();
                host.openFilePanel("browser");
            });
        }
        cardDivider(sessionCard);
        drawerRow(sessionCard, "lock", L10n.tr("锁定屏幕"), "", () -> {
            host.closeDrawer();
            actions.lockWorkstation();
        });
        if (secureAttentionVisible) {
            cardDivider(sessionCard);
            drawerRow(sessionCard, "lock", "Ctrl+Alt+Del", "", () -> {
                host.closeDrawer();
                actions.secureAttention();
            });
        }
        if (privacy.desktopAvailable()) {
            cardDivider(sessionCard);
            privacyRowView = drawerRowWithValueRef(sessionCard, "eye", L10n.tr("隐私屏"), () -> actions.togglePrivacy());
        }
        cardDivider(sessionCard);
        drawerSwitchRow(sessionCard, L10n.tr("静音"), muted, checked -> {
            if (checked != muted) actions.mute();
        });
        cardDivider(sessionCard);
        drawerRow(sessionCard, "chart", L10n.tr("网络状态"), "", () -> openSubPage("network"));
        body.addView(sessionCard);

        // Live privacy & file transfer feedback
        privacyFeedbackLabel = darkText("", 11, false, TEXT_SECONDARY);
        privacyFeedbackLabel.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), 0);
        body.addView(privacyFeedbackLabel);
        renderPrivacy();

        transferStatusLabel = darkText("", 11, false, TEXT_SECONDARY);
        transferStatusLabel.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), 0);
        body.addView(transferStatusLabel);

        saveReceivedBtn = ui.action(L10n.tr("保存收到的文件"), Color.WHITE, () -> {
            java.io.File single = host.singleSaveableFile();
            host.closeDrawer();
            if (single != null) actions.saveFile(single);
            else host.openFilePanel("files");
        });
        saveReceivedBtn.setTextSize(14);
        saveReceivedBtn.setMinHeight(ui.dp(44));
        saveReceivedBtn.setSingleLine(true);
        saveReceivedBtn.setEllipsize(TextUtils.TruncateAt.END);
        saveReceivedBtn.setBackground(ui.background(SessionControls.GLASS_ACCENT, 12));
        SessionControls.bindPressScale(saveReceivedBtn);
        LayoutParams saveLp = new LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(44));
        saveLp.topMargin = ui.dp(8);
        body.addView(saveReceivedBtn, saveLp);
        renderFileStatus();
    }

    private void confirmExitSession() {
        if (modalDialog != null && modalDialog.isShowing()) return;
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("退出远控"))
                .message(L10n.tr("断开后将返回首页"));
        if (actions.supportsDisconnectLock()) {
            dialog.option(L10n.tr("锁屏并断开"), false, false, () -> {
                host.closeDrawer();
                actions.disconnectLocked();
            });
        }
        dialog.buttons(L10n.tr("取消"), L10n.tr("断开连接"), true, () -> {
            host.closeDrawer();
            actions.disconnectNow();
        });
        modalDialog = dialog;
        dialog.setOnDismiss(() -> { if (modalDialog == dialog) modalDialog = null; });
        dialog.show();
    }

    private void appendMouseControlsToCard(LinearLayout card, boolean includePointerSpeedAndAccel) {
        if (includePointerSpeedAndAccel) {
            if (card.getChildCount() > 0) cardDivider(card);
            LinearLayout speedBox = ui.column();
            speedBox.setPadding(ui.dp(14), ui.dp(10), ui.dp(12), ui.dp(8));

            LinearLayout speedHeader = ui.row();
            speedHeader.addView(darkText(L10n.tr("指针速度"), 13, false, TEXT_PRIMARY),
                    new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            float initialSensitivity = PointerBallistics.loadSensitivity(mousePrefs);
            int defaultPct = PointerBallistics.sensitivityPercent(PointerBallistics.DEFAULT_SENSITIVITY);

            TextView speedPct = darkText(PointerBallistics.sensitivityPercent(initialSensitivity) + "%",
                    12, true, SessionControls.GLASS_ACCENT);
            speedPct.setFontFeatureSettings("tnum");
            speedHeader.addView(speedPct);

            TextView resetBtn = darkText(L10n.tr("重置"), 12, true, TEXT_SECONDARY);
            resetBtn.setGravity(Gravity.CENTER);
            resetBtn.setMinWidth(ui.dp(44));
            resetBtn.setMinHeight(ui.dp(44));
            resetBtn.setPadding(ui.dp(12), 0, ui.dp(12), 0);
            resetBtn.setBackground(SessionControls.glassShape(ui, SessionControls.GLASS_CONTROL, CARD_BORDER, 8));
            SessionControls.bindPressScale(resetBtn);
            LayoutParams resetLp = new LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(44));
            resetLp.leftMargin = ui.dp(8);
            speedHeader.addView(resetBtn, resetLp);
            speedBox.addView(speedHeader);

            // Steps of 5% from 25% to 200% -> 0..35 (default 100% -> 15)
            SeekBar slider = new SeekBar(getContext());
            slider.setMax(PointerBallistics.SLIDER_MAX_PROGRESS);
            int initialProgress = Math.max(0, Math.min(PointerBallistics.SLIDER_MAX_PROGRESS,
                    Math.round((PointerBallistics.sensitivityPercent(initialSensitivity) - PointerBallistics.SLIDER_MIN_PCT)
                            / (float) PointerBallistics.SLIDER_STEP_PCT)));
            slider.setProgress(initialProgress);
            slider.setProgressTintList(ColorStateList.valueOf(SessionControls.GLASS_ACCENT));
            slider.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
            slider.setProgressBackgroundTintList(ColorStateList.valueOf(0x28FFFFFF));
            slider.setContentDescription(L10n.tr("指针速度"));

            Runnable syncResetState = () -> {
                int pct = PointerBallistics.SLIDER_MIN_PCT + slider.getProgress() * PointerBallistics.SLIDER_STEP_PCT;
                boolean changed = pct != defaultPct;
                resetBtn.setEnabled(changed);
                resetBtn.setAlpha(changed ? 1f : 0.45f);
                resetBtn.setTextColor(changed ? TEXT_PRIMARY : TEXT_SECONDARY);
            };
            syncResetState.run();

            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    int pct = PointerBallistics.SLIDER_MIN_PCT + progress * PointerBallistics.SLIDER_STEP_PCT;
                    speedPct.setText(pct + "%");
                    syncResetState.run();
                    if (fromUser) {
                        PointerBallistics.saveSensitivity(mousePrefs, pct / 100f);
                        actions.onMousePreferencesChanged();
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar seekBar) {}
                @Override public void onStopTrackingTouch(SeekBar seekBar) {}
            });

            resetBtn.setClickable(true);
            resetBtn.setFocusable(true);
            resetBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                slider.setProgress(PointerBallistics.SLIDER_DEFAULT_PROGRESS);
                PointerBallistics.saveSensitivity(mousePrefs, PointerBallistics.DEFAULT_SENSITIVITY);
                actions.onMousePreferencesChanged();
            });

            LayoutParams sliderLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            sliderLp.topMargin = ui.dp(4);
            speedBox.addView(slider, sliderLp);
            card.addView(speedBox);

            cardDivider(card);
            drawerSwitchRow(card, L10n.tr("指针动态加速"), PointerBallistics.loadAcceleration(mousePrefs), checked -> {
                PointerBallistics.saveAcceleration(mousePrefs, checked);
                actions.onMousePreferencesChanged();
            });
        }

        if (card.getChildCount() > 0) cardDivider(card);
        drawerSwitchRow(card, L10n.tr("悬浮虚拟鼠标"), host.isVirtualMouseVisible(),
                host::setVirtualMouseVisible);

        cardDivider(card);
        drawerSwitchRow(card, L10n.tr("双指滚轮反向（自然滚动）"), PointerBallistics.loadNaturalScroll(mousePrefs), checked -> {
            PointerBallistics.saveNaturalScroll(mousePrefs, checked);
            actions.onMousePreferencesChanged();
        });
    }

    private void drawerSwitchRow(LinearLayout parent, String title, boolean checked,
                                 java.util.function.Consumer<Boolean> changed) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(48));
        row.setPadding(ui.dp(14), ui.dp(8), ui.dp(12), ui.dp(8));
        TextView titleTv = darkText(title, 13, false, TEXT_PRIMARY);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(titleTv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(getContext());
        ui.styleSwitch(sw, true);
        sw.setMinHeight(ui.dp(44));
        sw.setSwitchPadding(0);
        sw.setChecked(checked);
        sw.setContentDescription(title);
        sw.setOnCheckedChangeListener((b, isChecked) -> {
            b.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            changed.accept(isChecked);
        });
        row.addView(sw);
        parent.addView(row);
    }

    private void buildVideoPage() {
        videoFeedback = darkText("", 12, false, TEXT_SECONDARY);
        videoFeedback.setPadding(0, 0, 0, ui.dp(8));
        body.addView(videoFeedback);

        LinearLayout card = cardBox();
        card.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));

        card.addView(darkText(L10n.tr("被控端分辨率"), 12, false, TEXT_SECONDARY));
        ui.gap(card, 6);
        LinearLayout resRow = ui.row();
        resRow.setMinimumHeight(ui.dp(44));
        resRow.setPadding(ui.dp(12), 0, ui.dp(10), 0);
        resRow.setBackground(SessionControls.glassShape(ui, SessionControls.GLASS_CONTROL, CARD_BORDER, 10));
        resRow.setClickable(true);
        resRow.setFocusable(true);
        resRow.setOnClickListener(v -> chooseResolution());
        SessionControls.bindPressScale(resRow);
        resolutionLabel = darkText("", 13, true, TEXT_PRIMARY);
        resolutionLabel.setFontFeatureSettings("tnum");
        resolutionLabel.setSingleLine(true);
        resolutionLabel.setEllipsize(TextUtils.TruncateAt.END);
        resRow.addView(resolutionLabel, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        LayoutParams resChevLp = ui.size(16, 16);
        resChevLp.leftMargin = ui.dp(6);
        resRow.addView(ui.icon("chevron_down", SessionControls.GLASS_ICON_MUTED), resChevLp);
        resolutionRow = resRow;
        card.addView(resRow, ui.size(-1, 44));
        resolutionFeedback = darkText("", 11, false, TEXT_SECONDARY);
        resolutionFeedback.setPadding(0, ui.dp(4), 0, 0);
        card.addView(resolutionFeedback);
        renderResolutions();

        ui.gap(card, 12);
        videoRows.add(new VideoSegmentRow(card, 0, L10n.tr("画面质量"),
                new String[]{L10n.tr("低"), L10n.tr("中"), L10n.tr("高")}, new int[]{0, 1, 2}));
        ui.gap(card, 12);
        videoRows.add(new VideoSegmentRow(card, 1, L10n.tr("画面采集帧率"),
                new String[]{"30", "60", "90", "120", "144", "165", "180", "240"},
                new int[]{30, 60, 90, 120, 144, 165, 180, 240}));
        ui.gap(card, 12);
        videoRows.add(new VideoSegmentRow(card, 3, L10n.tr("最大码率"),
                new String[]{L10n.tr("自动"), "10M", "20M", "35M", "50M", "80M"},
                new int[]{0, 10_000_000, 20_000_000, 35_000_000, 50_000_000, 80_000_000}));
        ui.gap(card, 12);
        videoRows.add(new VideoSegmentRow(card, 2, L10n.tr("画面偏好"),
                RemoteVideoSettings.preferences(), new int[]{0, 1, 2}));
        ui.gap(card, 12);
        card.addView(darkText(L10n.tr("全面屏比例"), 12, false, TEXT_SECONDARY));
        ui.gap(card, 6);
        int fillIdx = mousePrefs.getBoolean("videoFillScreen", false) ? 1 : 0;
        card.addView(darkSegments(new String[]{L10n.tr("完整适应"), L10n.tr("铺满全屏")}, fillIdx, true, index -> {
            boolean fill = index == 1;
            mousePrefs.edit().putBoolean("videoFillScreen", fill).apply();
            actions.setVideoFillScreen(fill);
        }));
        body.addView(card);
        renderVideoSubPage();
    }

    private void buildNetworkPage() {
        endpointsExpanded = false;
        LinearLayout card = cardBox();
        card.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));

        trafficCells = new TextView[4][3];
        trafficRows = new LinearLayout[4];
        String[] names = {L10n.tr("视频"), L10n.tr("音频"), L10n.tr("数据"), L10n.tr("合计")};
        LinearLayout heading = trafficRow(card, "", new TextView[3], false);
        ((TextView) heading.getChildAt(1)).setText(L10n.tr("接收"));
        ((TextView) heading.getChildAt(2)).setText(L10n.tr("发送"));
        ((TextView) heading.getChildAt(3)).setText(L10n.tr("丢包率"));
        for (int i = 0; i < heading.getChildCount(); i++) {
            ((TextView) heading.getChildAt(i)).setTextColor(TEXT_SECONDARY);
        }
        for (int i = 0; i < 4; i++) {
            trafficRows[i] = trafficRow(card, names[i], trafficCells[i], i == 3);
        }

        ui.gap(card, 10);
        cardDivider(card);
        ui.gap(card, 10);

        String[] titles = {
                L10n.tr("帧率"), L10n.tr("分辨率"), L10n.tr("画面延时"), L10n.tr("连接延时（RTT）"),
                L10n.tr("连接方式"), L10n.tr("本端地址"), L10n.tr("对端地址"),
                L10n.tr("媒体加密"), L10n.tr("被控端编码器"), L10n.tr("控制端解码器")
        };
        networkDetails = new TextView[titles.length];
        for (int i = 0; i < titles.length; i++) {
            LinearLayout row = ui.row();
            boolean longVal = i >= LOCAL_ENDPOINT && i != ENCRYPTION;
            TextView title = darkText(titles[i], 12, false, TEXT_SECONDARY);
            if (i <= CONNECTION_MODE) {
                title.setSingleLine(true);
                title.setEllipsize(TextUtils.TruncateAt.END);
            }
            row.addView(title, longVal ? new LayoutParams(-2, -2) : new LayoutParams(0, -2, 1f));
            if (i == ENCRYPTION) {
                encryptionLock = ui.icon("lock", SessionControls.GLASS_GREEN);
                encryptionOpen = ui.icon("unlock", TEXT_SECONDARY);
                for (View icon : new View[]{encryptionLock, encryptionOpen}) {
                    LayoutParams p = ui.size(14, 14);
                    p.rightMargin = ui.dp(4);
                    row.addView(icon, p);
                }
            }
            TextView value = darkText("—", 12, false, TEXT_PRIMARY);
            value.setFontFeatureSettings("tnum");
            if (longVal) {
                value.setGravity(Gravity.END);
                boolean endpoint = i == LOCAL_ENDPOINT || i == REMOTE_ENDPOINT;
                value.setSingleLine(false);
                value.setMaxLines(endpoint ? 3 : 2);
                value.setEllipsize(TextUtils.TruncateAt.END);
                LayoutParams p = new LayoutParams(0, -2, 1f);
                p.leftMargin = ui.dp(8);
                row.addView(value, p);
            } else {
                row.addView(value);
            }
            if (i == CONNECTION_MODE) {
                modeChevron = ui.icon("chevron_right", SessionControls.GLASS_ACCENT);
                modeChevron.setVisibility(GONE);
                LayoutParams chevLp = ui.size(14, 14);
                chevLp.leftMargin = ui.dp(4);
                row.addView(modeChevron, chevLp);
                row.setMinimumHeight(ui.dp(44));
                SessionControls.bindPressScale(row);
                row.setOnClickListener(v -> {
                    endpointsExpanded = !endpointsExpanded;
                    renderNetworkSubPage();
                });
            }
            networkDetails[i] = value;
            LayoutParams layout = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            if (i > 0) layout.topMargin = ui.dp(7);
            card.addView(row, layout);
        }
        body.addView(card);
        renderNetworkSubPage();
    }

    private LinearLayout trafficRow(LinearLayout parent, String title, TextView[] cells, boolean total) {
        LinearLayout row = ui.row();
        row.setPadding(ui.dp(4), ui.dp(5), ui.dp(4), ui.dp(5));
        if (total) row.setBackground(ui.background(SessionControls.GLASS_ACCENT_SOFT, 8));
        parent.addView(row);
        TextView label = darkText(title, 11, total, TEXT_PRIMARY);
        label.setSingleLine(true);
        label.setAutoSizeTextTypeUniformWithConfiguration(8, 11, 1, TypedValue.COMPLEX_UNIT_SP);
        row.addView(label, ui.size(48, -2));
        for (int i = 0; i < 3; i++) {
            TextView cell = darkText("—", 11, total, TEXT_PRIMARY);
            cell.setGravity(Gravity.END);
            cell.setSingleLine(true);
            cell.setFontFeatureSettings("tnum");
            cell.setAutoSizeTextTypeUniformWithConfiguration(8, 11, 1, TypedValue.COMPLEX_UNIT_SP);
            LayoutParams p = i == 2 ? ui.size(46, -2) : new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            p.leftMargin = ui.dp(4);
            row.addView(cell, p);
            cells[i] = cell;
        }
        return row;
    }

    private void renderNetworkSubPage() {
        if (trafficCells == null) return;
        String[] names = {L10n.tr("视频"), L10n.tr("音频"), L10n.tr("数据"), L10n.tr("合计")};
        for (int i = 0; i < 4; i++) {
            RemoteNetworkStatistics.Traffic traffic = network.report == null ? null : network.report.traffic[i];
            String in = RemoteNetworkStatistics.bitrate(traffic == null ? -1 : traffic.inbound);
            String out = RemoteNetworkStatistics.bitrate(traffic == null ? -1 : traffic.outbound);
            String loss = RemoteNetworkStatistics.loss(traffic == null ? Double.NaN : traffic.loss);
            trafficCells[i][0].setText(in);
            trafficCells[i][1].setText(out);
            trafficCells[i][2].setText(loss);
            trafficRows[i].setContentDescription(L10n.format("{0}，接收 {1}，发送 {2}，丢包率 {3}", names[i], in, out, loss));
        }
        boolean direct = network.report != null && network.report.mode == 0
                && !network.report.localEndpoint.isEmpty() && !network.report.remoteEndpoint.isEmpty();
        if (!direct) endpointsExpanded = false;
        View modeRow = (View) networkDetails[CONNECTION_MODE].getParent();
        modeRow.setClickable(direct);
        modeRow.setFocusable(direct);
        String mode = network.mode();
        if (modeChevron != null) {
            modeChevron.setVisibility(direct ? VISIBLE : GONE);
            modeChevron.setName(endpointsExpanded ? "chevron_down" : "chevron_right");
        }
        String[] values = {
                network.fps + " FPS",
                network.resolution(),
                RemoteNetworkStatistics.latency(network.latency),
                RemoteNetworkStatistics.latency(network.rtt),
                mode,
                direct ? network.report.localEndpoint : "",
                direct ? network.report.remoteEndpoint : "",
                network.report == null ? "—" : network.report.srtp ? L10n.tr("SRTP 已启用") : L10n.tr("未启用"),
                network.remoteEncoder.isEmpty() ? "—" : network.remoteEncoder,
                network.localDecoder.isEmpty() ? "—" : network.localDecoder
        };
        for (int i = LOCAL_ENDPOINT; i <= REMOTE_ENDPOINT; i++) {
            ((View) networkDetails[i].getParent()).setVisibility(endpointsExpanded ? VISIBLE : GONE);
        }
        for (int i = 0; i < values.length; i++) {
            if (!TextUtils.equals(networkDetails[i].getText(), values[i])) {
                networkDetails[i].setText(values[i]);
            }
        }
        networkDetails[CONNECTION_MODE].setTextColor(direct ? SessionControls.GLASS_ACCENT : TEXT_PRIMARY);
        networkDetails[ENCRYPTION].setTextColor(network.report != null && network.report.srtp ? SessionControls.GLASS_GREEN : TEXT_SECONDARY);
        encryptionLock.setVisibility(network.report != null && network.report.srtp ? VISIBLE : GONE);
        encryptionOpen.setVisibility(network.report != null && !network.report.srtp ? VISIBLE : GONE);
    }

    private void renderResolutions() {
        if (resolutionRow == null || resolutionLabel == null) return;
        RemoteDisplayResolutions.Display display = resolutions.display(resolutionDisplay);
        boolean enabled = display != null && !display.modes.isEmpty() && !resolutions.pending;
        String labelText = display == null ? L10n.tr("设备不支持") : display.current.label();
        resolutionLabel.setText(labelText);
        resolutionRow.setContentDescription(L10n.tr("被控端分辨率") + "，" + labelText);
        resolutionRow.setEnabled(enabled);
        resolutionRow.setAlpha(enabled ? 1f : 0.45f);
        String feedback = resolutions.feedback();
        resolutionFeedback.setText(feedback);
        resolutionFeedback.setVisibility(feedback.isEmpty() ? GONE : VISIBLE);
    }

    private void chooseResolution() {
        RemoteDisplayResolutions.Display display = resolutions.display(resolutionDisplay);
        if (display == null || resolutions.pending || display.modes.isEmpty()) return;
        if (modalDialog != null && modalDialog.isShowing()) return;
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("被控端分辨率"));
        for (int i = 0; i < display.modes.size(); i++) {
            RemoteDisplayResolutions.Mode mode = display.modes.get(i);
            dialog.option(mode.label(), display.current.same(mode), false, () -> {
                RemoteDisplayResolutions.Display current = resolutions.display(resolutionDisplay);
                if (current != null && current.id == display.id && current.key.equals(display.key)) {
                    actions.displayResolution(mode);
                }
            });
        }
        dialog.buttons(L10n.tr("取消"), null, false, null);
        modalDialog = dialog;
        dialog.setOnDismiss(() -> { if (modalDialog == dialog) modalDialog = null; });
        dialog.show();
    }

    private void renderVideoSubPage() {
        if (videoFeedback != null) {
            String fb = settings.feedback();
            if (fb.isEmpty() && settings.supported && !settings.highFrameRate) {
                fb = L10n.tr("对方设备不支持高帧率采集（最高 60 fps）");
            }
            videoFeedback.setText(fb);
            videoFeedback.setVisibility(fb.isEmpty() ? GONE : VISIBLE);
        }
        for (VideoSegmentRow row : videoRows) row.render();
    }

    private void renderPrivacy() {
        long now = android.os.SystemClock.elapsedRealtime();
        privacy.tick(now);
        if (privacyFeedbackLabel != null) {
            String fb = privacy.feedback(now);
            privacyFeedbackLabel.setText(fb);
            privacyFeedbackLabel.setVisibility(fb.isEmpty() ? GONE : VISIBLE);
        }
        if (privacyRowView != null && privacyValueLabel != null) {
            boolean canToggle = privacy.canToggle(now);
            privacyValueLabel.setText(privacy.active() ? L10n.tr("已开启") : L10n.tr("已关闭"));
            privacyValueLabel.setTextColor(privacy.active() ? SessionControls.GLASS_ACCENT : TEXT_SECONDARY);
            privacyRowView.setEnabled(canToggle);
            privacyRowView.setAlpha(canToggle ? 1f : 0.45f);
        }
    }

    private void renderFileStatus() {
        if (transferStatusLabel != null) {
            transferStatusLabel.setText(transferStatus);
            transferStatusLabel.setVisibility(transferStatus.isEmpty() ? GONE : VISIBLE);
        }
        if (saveReceivedBtn != null) {
            int count = host.fileCount();
            java.io.File single = host.singleSaveableFile();
            if (single != null) {
                saveReceivedBtn.setText(L10n.tr("保存收到的文件"));
                saveReceivedBtn.setVisibility(VISIBLE);
            } else if (count > 0 || hasReceivedFile) {
                saveReceivedBtn.setText(L10n.tr("查看文件传输") + (count > 0 ? " (" + count + ")" : ""));
                saveReceivedBtn.setVisibility(VISIBLE);
            } else {
                saveReceivedBtn.setVisibility(GONE);
            }
        }
    }

    private void showProfileManagerDialog() {
        if (modalDialog != null && modalDialog.isShowing()) return;
        List<FloatingKeymapStore.Profile> list = keymapStore.profiles();
        FloatingKeymapStore.Profile current = keymapStore.activeProfile();
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("切换操控方案"));
        for (FloatingKeymapStore.Profile profile : list) {
            dialog.option(profile.name + " (" + profile.widgets.size() + ")",
                    profile.id.equals(current.id), false, () -> {
                        keymapStore.selectProfile(profile.id);
                        host.onKeymapChanged();
                        rebuild();
                    });
        }
        TextView newBtn = ui.glassButton(L10n.tr("新建"), TEXT_PRIMARY,
                SessionControls.GLASS_CONTROL, CARD_BORDER, () -> {
                    if (modalDialog != null) modalDialog.dismiss();
                    promptCreateOrRenameProfile(true, null);
                });
        TextView renameBtn = ui.glassButton(L10n.tr("改名"), TEXT_PRIMARY,
                SessionControls.GLASS_CONTROL, CARD_BORDER, () -> {
                    if (modalDialog != null) modalDialog.dismiss();
                    promptCreateOrRenameProfile(false, keymapStore.activeProfile());
                });
        TextView dupBtn = ui.glassButton(L10n.tr("复制"), TEXT_PRIMARY,
                SessionControls.GLASS_CONTROL, CARD_BORDER, () -> {
                    if (modalDialog != null) modalDialog.dismiss();
                    keymapStore.duplicateProfile(keymapStore.activeProfile().id);
                    host.onKeymapChanged();
                    rebuild();
                });
        TextView delBtn = ui.glassButton(L10n.tr("删除"), SessionControls.GLASS_RED,
                SessionControls.GLASS_RED_SOFT, SessionControls.GLASS_RED_STROKE, () -> {
                    if (modalDialog != null) modalDialog.dismiss();
                    confirmDeleteProfile(keymapStore.activeProfile());
                });
        dialog.footerRow(newBtn, renameBtn, dupBtn, delBtn);
        dialog.buttons(L10n.tr("关闭"), null, false, null);
        modalDialog = dialog;
        dialog.setOnDismiss(() -> { if (modalDialog == dialog) modalDialog = null; });
        dialog.show();
    }

    private void promptCreateOrRenameProfile(boolean create, FloatingKeymapStore.Profile target) {
        if (modalDialog != null && modalDialog.isShowing()) return;
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr(create ? "新建操控方案" : "修改方案名称"));
        EditText input = dialog.input(L10n.tr("方案名称"), InputType.TYPE_CLASS_TEXT);
        String initial = create ? keymapStore.suggestNewProfileName() : (target == null ? "" : target.name);
        input.setText(initial);
        input.setSelection(initial.length());
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(32)});
        LinearLayout wrap = ui.column();
        wrap.setPadding(0, ui.dp(6), 0, 0);
        wrap.addView(input, ui.size(-1, 46));
        dialog.add(wrap);
        dialog.buttons(L10n.tr("取消"), L10n.tr("保存"), false, () -> {
            String val = input.getText().toString().trim();
            if (create) {
                keymapStore.createProfile(val);
            } else if (target != null && !val.isEmpty()) {
                keymapStore.renameProfile(target.id, val);
            }
            host.onKeymapChanged();
            rebuild();
        });
        modalDialog = dialog;
        dialog.setOnDismiss(() -> { if (modalDialog == dialog) modalDialog = null; });
        dialog.show();
    }

    private void confirmDeleteProfile(FloatingKeymapStore.Profile target) {
        if (target == null) return;
        if (modalDialog != null && modalDialog.isShowing()) return;
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("删除操控方案？"))
                .message(target.name)
                .buttons(L10n.tr("取消"), L10n.tr("删除"), true, () -> {
                    keymapStore.deleteProfile(target.id);
                    host.onKeymapChanged();
                    rebuild();
                });
        modalDialog = dialog;
        dialog.setOnDismiss(() -> { if (modalDialog == dialog) modalDialog = null; });
        dialog.show();
    }

    private LayoutParams tileLp(int leftMarginDp) {
        LayoutParams lp = new LayoutParams(0, ui.dp(58), 1f);
        if (leftMarginDp > 0) lp.leftMargin = ui.dp(leftMarginDp);
        return lp;
    }

    private View quickTile(String iconName, String title, boolean active, boolean destructive, Runnable click) {
        LinearLayout tile = ui.column();
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6));
        // active 只高亮图标/文字与描边，背景保持卡片深色，避免一屏多个蓝块稀释主按钮。
        int bgColor = destructive ? SessionControls.GLASS_RED_SOFT : CARD_BG;
        int strokeColor = destructive ? SessionControls.GLASS_RED_STROKE
                : active ? SessionControls.GLASS_ACCENT_STROKE : CARD_BORDER;
        int iconColor = destructive ? SessionControls.GLASS_RED
                : active ? SessionControls.GLASS_ACCENT : TEXT_PRIMARY;
        int labelColor = destructive ? SessionControls.GLASS_RED
                : active ? SessionControls.GLASS_ACCENT : TEXT_PRIMARY;
        tile.setBackground(SessionControls.glassShape(ui, bgColor, strokeColor, 12));

        tile.addView(ui.icon(iconName, iconColor), ui.size(18, 18));
        ui.gap(tile, 4);
        TextView cap = darkText(title, 10, active, labelColor);
        cap.setSingleLine(true);
        cap.setEllipsize(TextUtils.TruncateAt.END);
        cap.setGravity(Gravity.CENTER);
        cap.setAutoSizeTextTypeUniformWithConfiguration(9, 11, 1, TypedValue.COMPLEX_UNIT_SP);
        tile.addView(cap, new LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(15)));

        tile.setContentDescription(title);
        tile.setClickable(true);
        tile.setFocusable(true);
        SessionControls.bindPressScale(tile);
        tile.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            click.run();
        });
        return tile;
    }

    private FrameLayout iconCircle(String iconName, String desc, Runnable click) {
        FrameLayout box = new FrameLayout(getContext());
        FrameLayout pill = new FrameLayout(getContext());
        pill.setBackground(SessionControls.glassShape(ui, SessionControls.GLASS_CONTROL, CARD_BORDER, 17));
        pill.addView(ui.icon(iconName, TEXT_PRIMARY), new FrameLayout.LayoutParams(ui.dp(17), ui.dp(17), Gravity.CENTER));
        box.addView(pill, new FrameLayout.LayoutParams(ui.dp(34), ui.dp(34), Gravity.CENTER));
        box.setContentDescription(desc);
        box.setClickable(true);
        box.setFocusable(true);
        SessionControls.bindPressScale(box);
        box.setOnClickListener(v -> click.run());
        return box;
    }

    private void sectionTitle(String title) {
        TextView tv = darkText(title, 11, true, TEXT_SECONDARY);
        tv.setPadding(ui.dp(4), 0, 0, ui.dp(5));
        body.addView(tv);
    }

    private LinearLayout cardBox() {
        LinearLayout card = ui.column();
        card.setBackground(SessionControls.glassShape(ui, CARD_BG, Color.TRANSPARENT, 14));
        card.setForeground(SessionControls.glassShape(ui, Color.TRANSPARENT, CARD_BORDER, 14));
        MobileUi.clipRounded(card, ui.dp(14));
        return card;
    }

    private void cardDivider(LinearLayout parent) {
        View line = new View(getContext());
        line.setBackgroundColor(CARD_BORDER);
        parent.addView(line, new LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(0.5f))));
    }

    private View drawerRow(LinearLayout parent, String iconName, String title, String detail, Runnable click) {
        return drawerRow(parent, iconName, title, detail, click, true);
    }

    private View drawerRow(LinearLayout parent, String iconName, String title, String detail, Runnable click,
                           boolean enabled) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(48));
        row.setPadding(ui.dp(12), ui.dp(10), ui.dp(10), ui.dp(10));
        row.addView(ui.icon(iconName, SessionControls.GLASS_ICON_MUTED), ui.size(18, 18));
        TextView titleTv = darkText(title, 13, false, TEXT_PRIMARY);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams tlp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(10);
        row.addView(titleTv, tlp);
        if (!detail.isEmpty()) {
            TextView detailTv = darkText(detail, 12, false, TEXT_SECONDARY);
            detailTv.setMaxWidth(ui.dp(116));
            detailTv.setSingleLine(true);
            detailTv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(detailTv);
        }
        LayoutParams clp = ui.size(14, 14);
        clp.leftMargin = ui.dp(4);
        row.addView(ui.icon("chevron_right", SessionControls.GLASS_ICON_MUTED), clp);
        row.setContentDescription(title + (detail.isEmpty() ? "" : "，" + detail));
        row.setEnabled(enabled);
        row.setAlpha(enabled ? 1f : 0.45f);
        row.setClickable(enabled);
        row.setFocusable(enabled);
        SessionControls.bindPressScale(row);
        row.setOnClickListener(v -> { if (enabled) click.run(); });
        parent.addView(row);
        return row;
    }

    private View drawerRowWithValueRef(LinearLayout parent, String iconName, String title, Runnable click) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(48));
        row.setPadding(ui.dp(12), ui.dp(10), ui.dp(10), ui.dp(10));
        row.addView(ui.icon(iconName, SessionControls.GLASS_ICON_MUTED), ui.size(18, 18));
        TextView titleTv = darkText(title, 13, false, TEXT_PRIMARY);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams tlp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(10);
        row.addView(titleTv, tlp);
        privacyValueLabel = darkText("", 12, false, TEXT_SECONDARY);
        privacyValueLabel.setSingleLine(true);
        privacyValueLabel.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(privacyValueLabel);
        LayoutParams clp = ui.size(14, 14);
        clp.leftMargin = ui.dp(4);
        row.addView(ui.icon("chevron_right", SessionControls.GLASS_ICON_MUTED), clp);
        row.setClickable(true);
        row.setFocusable(true);
        SessionControls.bindPressScale(row);
        row.setOnClickListener(v -> click.run());
        parent.addView(row);
        return row;
    }

    private View darkSegments(String[] titles, int selectedIndex, boolean enabled,
                              java.util.function.IntConsumer changed) {
        // 帧率/码率等长选项行始终横向滚动，避免在窄抽屉里把字号压缩到 9sp。
        boolean scrollable = titles.length > 3;
        LinearLayout bar = ui.row();
        bar.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
        if (!scrollable) {
            bar.setBackground(SessionControls.glassShape(ui, SessionControls.GLASS_GROOVE, Color.TRANSPARENT, 12));
            bar.setForeground(SessionControls.glassShape(ui, Color.TRANSPARENT, CARD_BORDER, 12));
            MobileUi.clipRounded(bar, ui.dp(12));
        }
        TextView[] items = new TextView[titles.length];
        java.util.function.IntConsumer applyStyle = sel -> {
            for (int i = 0; i < items.length; i++) {
                boolean active = i == sel;
                items[i].setTextColor(active ? TEXT_PRIMARY : TEXT_SECONDARY);
                items[i].setTypeface(Typeface.create("sans-serif-medium", active ? Typeface.BOLD : Typeface.NORMAL));
                items[i].setBackground(active
                        ? SessionControls.glassShape(ui, SessionControls.GLASS_SEGMENT_ACTIVE, SessionControls.GLASS_HAIRLINE_STRONG, 9)
                        : null);
            }
        };
        final int[] current = {selectedIndex >= 0 && selectedIndex < titles.length ? selectedIndex : -1};
        for (int i = 0; i < titles.length; i++) {
            final int idx = i;
            TextView tv = ui.action(titles[i], TEXT_PRIMARY, () -> {
                if (current[0] == idx) return;
                current[0] = idx;
                applyStyle.accept(idx);
                changed.accept(idx);
            });
            tv.setTextSize(12);
            tv.setMinHeight(0);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setFontFeatureSettings("tnum");
            tv.setEnabled(enabled);
            tv.setAlpha(enabled ? 1f : 0.45f);
            SessionControls.bindPressScale(tv);
            items[i] = tv;
            if (scrollable) {
                tv.setMinWidth(ui.dp(46));
                tv.setPadding(ui.dp(10), 0, ui.dp(10), 0);
                bar.addView(tv, new LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(38)));
            } else {
                tv.setAutoSizeTextTypeUniformWithConfiguration(10, 12, 1, TypedValue.COMPLEX_UNIT_SP);
                tv.setPadding(ui.dp(6), 0, ui.dp(6), 0);
                bar.addView(tv, new LayoutParams(0, ui.dp(38), 1f));
            }
        }
        applyStyle.accept(current[0]);
        if (!scrollable) return bar;
        HorizontalScrollView scrollBar = new HorizontalScrollView(getContext());
        scrollBar.setHorizontalScrollBarEnabled(false);
        scrollBar.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scrollBar.setFillViewport(true);
        scrollBar.setBackground(SessionControls.glassShape(ui, SessionControls.GLASS_GROOVE, Color.TRANSPARENT, 12));
        scrollBar.setForeground(SessionControls.glassShape(ui, Color.TRANSPARENT, CARD_BORDER, 12));
        MobileUi.clipRounded(scrollBar, ui.dp(12));
        scrollBar.addView(bar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        if (current[0] >= 0) {
            final TextView activeView = items[current[0]];
            scrollBar.post(() -> {
                int target = activeView.getLeft() - (scrollBar.getWidth() - activeView.getWidth()) / 2;
                scrollBar.scrollTo(Math.max(0, target), 0);
            });
        }
        return scrollBar;
    }

    private TextView darkText(String value, int sp, boolean bold, int color) {
        TextView tv = ui.text(value, sp, bold);
        tv.setTextColor(color);
        return tv;
    }

    private final class VideoSegmentRow {
        final int field;
        final int[] values;
        final LinearLayout container;
        final String[] labels;
        final TextView customButton;

        VideoSegmentRow(LinearLayout parent, int field, String title, String[] labels, int[] values) {
            this.field = field;
            this.labels = labels;
            this.values = values;
            LinearLayout header = ui.row();
            header.setGravity(Gravity.CENTER_VERTICAL);
            TextView titleView = darkText(title, 12, false, TEXT_SECONDARY);
            titleView.setSingleLine(true);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            header.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));
            if (field == 1 || field == 3) {
                customButton = darkText("", 11, true, SessionControls.GLASS_ACCENT);
                customButton.setFontFeatureSettings("tnum");
                customButton.setMinHeight(ui.dp(44));
                customButton.setGravity(Gravity.CENTER_VERTICAL);
                customButton.setPadding(ui.dp(8), 0, ui.dp(2), 0);
                SessionControls.bindPressScale(customButton);
                customButton.setOnClickListener(v -> {
                    if (settings.supported) promptCustomValue();
                });
                header.addView(customButton);
            } else {
                customButton = null;
            }
            parent.addView(header);
            ui.gap(parent, 5);
            container = ui.column();
            parent.addView(container);
            render();
        }

        private void promptCustomValue() {
            if (modalDialog != null && modalDialog.isShowing()) return;
            boolean isFps = field == 1;
            int maxFps = settings.highFrameRate ? 240 : 60;
            String hint = isFps ? ("15 - " + maxFps) : "0 - 100 (0 = " + L10n.tr("自动") + ")";
            int cur = isFps ? settings.selection.frameRate : settings.selection.maxBitrateBps / 1_000_000;
            MobileUi.GlassDialog dialog = ui.glassDialog(
                    isFps ? L10n.tr("自定义采集帧率 (fps)") : L10n.tr("自定义最大码率 (Mbps)"));
            EditText input = dialog.input(hint, InputType.TYPE_CLASS_NUMBER);
            input.setText(String.valueOf(cur));
            input.setSelection(input.getText().length());
            LinearLayout wrap = ui.column();
            wrap.setPadding(0, ui.dp(6), 0, 0);
            wrap.addView(input, ui.size(-1, 46));
            dialog.add(wrap);
            dialog.buttons(L10n.tr("取消"), L10n.tr("确定"), false, () -> {
                try {
                    int v = Integer.parseInt(input.getText().toString().trim());
                    if (isFps) {
                        if (v >= 15 && v <= maxFps) actions.videoSettings(1, v);
                    } else {
                        if (v >= 0 && v <= 100) actions.videoSettings(3, v * 1_000_000);
                    }
                } catch (NumberFormatException ignored) { }
            });
            modalDialog = dialog;
            dialog.setOnDismiss(() -> { if (modalDialog == dialog) modalDialog = null; });
            dialog.show();
        }

        int currentValue() {
            if (field == 0) return settings.selection.quality;
            if (field == 1) return settings.selection.frameRate;
            if (field == 3) return settings.selection.maxBitrateBps;
            return settings.selection.preference;
        }

        int selectionIndex() {
            int selected = currentValue();
            for (int i = 0; i < values.length; i++) {
                if (values[i] == selected) return i;
            }
            return -1;
        }

        void render() {
            if (customButton != null) {
                int cur = currentValue();
                if (field == 1) {
                    customButton.setText(cur + " fps · " + L10n.tr("自定义"));
                } else {
                    customButton.setText((cur == 0 ? L10n.tr("自动") : (cur / 1_000_000) + " Mbps") + " · " + L10n.tr("自定义"));
                }
                customButton.setAlpha(settings.supported ? 1f : 0.45f);
            }
            String[] activeLabels = (field == 1 && !settings.highFrameRate)
                    ? new String[]{"30", "60"} : labels;
            int[] activeValues = (field == 1 && !settings.highFrameRate)
                    ? new int[]{30, 60} : values;
            int selected = currentValue();
            int sel = -1;
            for (int i = 0; i < activeValues.length; i++) {
                if (activeValues[i] == selected) {
                    sel = i;
                    break;
                }
            }
            container.removeAllViews();
            container.addView(darkSegments(activeLabels, sel, settings.supported,
                    idx -> actions.videoSettings(field, activeValues[idx])));
        }
    }
}
