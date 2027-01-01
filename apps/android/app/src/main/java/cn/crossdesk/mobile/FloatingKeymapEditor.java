package cn.crossdesk.mobile;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Full-screen visual drag-and-drop floating keymap editor over the live desktop video.
 */
@SuppressLint("ViewConstructor")
final class FloatingKeymapEditor extends FrameLayout {
    interface Listener {
        void onSaved();
        void onCancelled();
    }

    private final MobileUi ui;
    private final FloatingKeymapStore store;
    private final String profileId;
    private String profileName;
    private String platform;
    private final Listener listener;

    private static final int MAX_UNDO_STEPS = 10;
    private final List<FloatingKeymapStore.Widget> workingWidgets = new ArrayList<>();
    private final ArrayDeque<List<FloatingKeymapStore.Widget>> undoStack = new ArrayDeque<>();
    private final FrameLayout stage;
    private final FrameLayout topShell;
    private final LinearLayout topBar;
    private final TextView profileNameLabel;
    private final LinearLayout propertyCard;
    private final TextView selectedTitleLabel;
    private final TextView editLabelBtn;
    private final TextView editBindingBtn;
    private final TextView sizeValueLabel;
    private final SeekBar sizeSeek;
    private final TextView opacityValueLabel;
    private final SeekBar opacitySeek;
    private final LinearLayout slidersBox;
    private final LinearLayout sizeRow;
    private final LinearLayout opRow;
    private final View sliderSpacer;
    private int safeLeft, safeTop, safeRight, safeBottom;

    private String selectedWidgetId;
    private boolean updatingSliders;
    private boolean showCenterGuidesX, showCenterGuidesY;
    private int addSpawnIndex;
    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    FloatingKeymapEditor(Context context, MobileUi ui, FloatingKeymapStore store,
                         String platform, Listener listener) {
        super(context);
        this.ui = ui;
        this.store = store;
        this.platform = platform == null ? "windows" : platform;
        this.listener = listener;

        FloatingKeymapStore.Profile current = store.activeProfile();
        this.profileId = current.id;
        this.profileName = current.name;
        this.workingWidgets.addAll(current.copyWidgets(false));

        setBackgroundColor(0x55000000);
        setClickable(true);
        setFocusable(true);
        setElevation(ui.dp(24));

        guidePaint.setColor(0x660A84FF);
        guidePaint.setStrokeWidth(Math.max(1f, ui.dp(1f)));

        stage = new FrameLayout(context) {
            @Override protected void dispatchDraw(Canvas canvas) {
                if (showCenterGuidesX) {
                    float cx = getWidth() / 2f;
                    canvas.drawLine(cx, 0, cx, getHeight(), guidePaint);
                }
                if (showCenterGuidesY) {
                    float cy = getHeight() / 2f;
                    canvas.drawLine(0, cy, getWidth(), cy, guidePaint);
                }
                super.dispatchDraw(canvas);
            }
        };
        stage.setClipChildren(false);
        stage.setOnClickListener(v -> selectWidget(null));
        addView(stage, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // Top Frosted Bar
        topShell = new FrameLayout(context);
        topShell.setBackground(SessionControls.glassShape(
                ui, SessionControls.GLASS_SURFACE_92, Color.TRANSPARENT, 14));
        topShell.setForeground(SessionControls.glassShape(
                ui, Color.TRANSPARENT, SessionControls.GLASS_HAIRLINE, 14));
        MobileUi.clipRounded(topShell, ui.dp(14));
        topShell.setElevation(ui.dp(12));
        topShell.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));

        HorizontalScrollView topScroll = new HorizontalScrollView(context);
        topScroll.setHorizontalScrollBarEnabled(false);
        topBar = ui.row();
        topScroll.addView(topBar, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        topShell.addView(topScroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        LinearLayout namePill = ui.row();
        namePill.setBackground(pillBg(SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE));
        namePill.setMinimumHeight(ui.dp(44));
        namePill.setPadding(ui.dp(12), 0, ui.dp(10), 0);
        profileNameLabel = label(profileName, 12, true, SessionControls.GLASS_TEXT_PRIMARY);
        profileNameLabel.setMaxWidth(ui.dp(132));
        profileNameLabel.setSingleLine(true);
        profileNameLabel.setEllipsize(TextUtils.TruncateAt.END);
        namePill.addView(profileNameLabel);
        MobileUi.Icon editIcon = ui.icon("edit", SessionControls.GLASS_ICON_MUTED);
        LinearLayout.LayoutParams editLp = ui.size(16, 16);
        editLp.leftMargin = ui.dp(6);
        namePill.addView(editIcon, editLp);
        namePill.setClickable(true);
        namePill.setFocusable(true);
        SessionControls.bindPressScale(namePill);
        namePill.setOnClickListener(v -> promptRenameProfile());
        topBar.addView(namePill, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(44)));

        addBarButton(topBar, "+ " + L10n.tr("单个按键"), SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE,
                SessionControls.GLASS_TEXT_PRIMARY, this::promptAddSingleKey);
        addBarButton(topBar, "+ " + L10n.tr("组合键"), SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE,
                SessionControls.GLASS_TEXT_PRIMARY, this::promptAddComboKey);
        addBarButton(topBar, "+ " + L10n.tr("鼠标/功能"), SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE,
                SessionControls.GLASS_TEXT_PRIMARY, this::promptAddMouseOrAction);
        addBarButton(topBar, L10n.tr("整理"), SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE,
                SessionControls.GLASS_TEXT_PRIMARY, this::promptOrganizeMenu);
        addBarButton(topBar, L10n.tr("清空"), SessionControls.GLASS_RED_SOFT, SessionControls.GLASS_RED_STROKE,
                SessionControls.GLASS_RED, this::confirmClearAll);
        addBarButton(topBar, L10n.tr("取消"), SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE,
                SessionControls.GLASS_TEXT_SECONDARY, listener::onCancelled);
        // 唯一主按钮（#0A84FF）
        addBarButton(topBar, L10n.tr("保存"), SessionControls.GLASS_ACCENT, Color.TRANSPARENT,
                Color.WHITE, this::commitSave);

        LayoutParams topParams = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        topParams.setMargins(ui.dp(8), ui.dp(8), ui.dp(8), 0);
        addView(topShell, topParams);

        // Compact Selected Widget Property Bar
        propertyCard = ui.column();
        propertyCard.setBackground(SessionControls.glassShape(
                ui, SessionControls.GLASS_SURFACE_92, SessionControls.GLASS_HAIRLINE, 16));
        propertyCard.setElevation(ui.dp(12));
        propertyCard.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        propertyCard.setClickable(true);
        propertyCard.setVisibility(GONE);

        LinearLayout propHeader = ui.row();
        selectedTitleLabel = label("", 13, true, SessionControls.GLASS_TEXT_PRIMARY);
        selectedTitleLabel.setSingleLine(true);
        selectedTitleLabel.setEllipsize(TextUtils.TruncateAt.END);
        propHeader.addView(selectedTitleLabel, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        editLabelBtn = smallActionChip(L10n.tr("改标签"), SessionControls.GLASS_CONTROL,
                SessionControls.GLASS_HAIRLINE, SessionControls.GLASS_TEXT_PRIMARY, this::promptEditSelectedLabel);
        propHeader.addView(editLabelBtn, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(44)));

        editBindingBtn = smallActionChip(L10n.tr("改按键"), SessionControls.GLASS_CONTROL,
                SessionControls.GLASS_HAIRLINE, SessionControls.GLASS_TEXT_PRIMARY, this::promptEditSelectedBinding);
        LinearLayout.LayoutParams bindLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(44));
        bindLp.leftMargin = ui.dp(6);
        propHeader.addView(editBindingBtn, bindLp);

        TextView deleteBtn = smallActionChip(L10n.tr("删除"), SessionControls.GLASS_RED_SOFT,
                SessionControls.GLASS_RED_STROKE, SessionControls.GLASS_RED, this::deleteSelectedWidget);
        LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(44));
        delLp.leftMargin = ui.dp(6);
        propHeader.addView(deleteBtn, delLp);
        propertyCard.addView(propHeader);

        ui.gap(propertyCard, 8);

        // 大小 / 透明度滑块容器：横屏矮高度(<440dp)合并为左右双列同行排布，否则上下两行
        slidersBox = ui.column();
        sizeRow = ui.row();
        TextView sizeCap = label(L10n.tr("大小"), 12, false, SessionControls.GLASS_TEXT_SECONDARY);
        sizeRow.addView(sizeCap, ui.size(36, -2));
        sizeSeek = new SeekBar(context);
        sizeSeek.setMax(FloatingKeymapStore.MAX_SIZE_DP - FloatingKeymapStore.MIN_SIZE_DP);
        sizeSeek.setProgressTintList(ColorStateList.valueOf(SessionControls.GLASS_ACCENT));
        sizeSeek.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        sizeSeek.setProgressBackgroundTintList(ColorStateList.valueOf(0x28FFFFFF));
        sizeRow.addView(sizeSeek, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        sizeValueLabel = label("48", 12, true, SessionControls.GLASS_TEXT_PRIMARY);
        sizeValueLabel.setGravity(Gravity.END);
        sizeValueLabel.setFontFeatureSettings("tnum");
        sizeRow.addView(sizeValueLabel, ui.size(38, -2));
        slidersBox.addView(sizeRow, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        sliderSpacer = new View(context);
        slidersBox.addView(sliderSpacer, new LinearLayout.LayoutParams(1, ui.dp(4)));

        opRow = ui.row();
        TextView opCap = label(L10n.tr("透明"), 12, false, SessionControls.GLASS_TEXT_SECONDARY);
        opRow.addView(opCap, ui.size(36, -2));
        opacitySeek = new SeekBar(context);
        opacitySeek.setMax(80); // 20%..100%
        opacitySeek.setProgressTintList(ColorStateList.valueOf(SessionControls.GLASS_ACCENT));
        opacitySeek.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        opacitySeek.setProgressBackgroundTintList(ColorStateList.valueOf(0x28FFFFFF));
        opRow.addView(opacitySeek, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        opacityValueLabel = label("78%", 12, true, SessionControls.GLASS_TEXT_PRIMARY);
        opacityValueLabel.setGravity(Gravity.END);
        opacityValueLabel.setFontFeatureSettings("tnum");
        opRow.addView(opacityValueLabel, ui.size(38, -2));
        slidersBox.addView(opRow, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        propertyCard.addView(slidersBox);

        SeekBar.OnSeekBarChangeListener seekListener = new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (updatingSliders) return;
                FloatingKeymapStore.Widget sel = findSelected();
                if (sel == null) return;
                if (bar == sizeSeek) {
                    sel.sizeDp = FloatingKeymapStore.MIN_SIZE_DP + progress;
                    sizeValueLabel.setText(String.valueOf(sel.sizeDp));
                } else {
                    int pct = 20 + progress;
                    sel.opacity = pct / 100f;
                    opacityValueLabel.setText(String.format(java.util.Locale.ROOT, "%d%%", pct));
                }
                renderStage();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        };
        sizeSeek.setOnSeekBarChangeListener(seekListener);
        opacitySeek.setOnSeekBarChangeListener(seekListener);

        LayoutParams propParams = new LayoutParams(ui.dp(420), LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        propParams.setMargins(ui.dp(10), ui.dp(68), ui.dp(10), ui.dp(10));
        addView(propertyCard, propParams);

        topShell.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (v.getVisibility() == GONE) return;
            int barHeight = bottom - top;
            if (barHeight <= 0) return;
            LayoutParams propLp = (LayoutParams) propertyCard.getLayoutParams();
            int targetTopMargin = computePropertyTopMargin(propLp.gravity, barHeight);
            if (propLp.topMargin != targetTopMargin) {
                propLp.topMargin = targetTopMargin;
                propertyCard.post(propertyCard::requestLayout);
            }
        });

        renderStage();
    }

    void setSafeInsets(int left, int top, int right, int bottom) {
        int nl = Math.max(0, left), nt = Math.max(0, top), nr = Math.max(0, right), nb = Math.max(0, bottom);
        if (safeLeft == nl && safeTop == nt && safeRight == nr && safeBottom == nb) return;
        safeLeft = nl; safeTop = nt; safeRight = nr; safeBottom = nb;
        LayoutParams topLp = (LayoutParams) topShell.getLayoutParams();
        topLp.setMargins(safeLeft + ui.dp(8), safeTop + ui.dp(8), safeRight + ui.dp(8), 0);
        topShell.setLayoutParams(topLp);
        LayoutParams propLp = (LayoutParams) propertyCard.getLayoutParams();
        int barH = topShell.getVisibility() != GONE ? topShell.getMeasuredHeight() : 0;
        propLp.setMargins(safeLeft + ui.dp(10), computePropertyTopMargin(propLp.gravity, barH),
                safeRight + ui.dp(10), safeBottom + ui.dp(10));
        propertyCard.setLayoutParams(propLp);
    }

    private int computePropertyTopMargin(int gravity, int barHeight) {
        boolean dockedTop = (gravity & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.TOP;
        if (!dockedTop) return safeTop + ui.dp(8);
        int h = barHeight > 0 ? barHeight : ui.dp(60);
        return safeTop + ui.dp(8) + h + ui.dp(8);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h = MeasureSpec.getSize(heightSpec);
        float density = getResources().getDisplayMetrics().density;
        boolean compactLandscape = density > 0 && (h / density) < 440f;
        int wantOrientation = compactLandscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL;
        if (slidersBox.getOrientation() != wantOrientation) {
            slidersBox.setOrientation(wantOrientation);
            LinearLayout.LayoutParams sLp = (LinearLayout.LayoutParams) sizeRow.getLayoutParams();
            LinearLayout.LayoutParams oLp = (LinearLayout.LayoutParams) opRow.getLayoutParams();
            LinearLayout.LayoutParams gapLp = (LinearLayout.LayoutParams) sliderSpacer.getLayoutParams();
            if (compactLandscape) {
                sLp.width = 0; sLp.weight = 1f;
                oLp.width = 0; oLp.weight = 1f;
                gapLp.width = ui.dp(12); gapLp.height = 1;
            } else {
                sLp.width = LayoutParams.MATCH_PARENT; sLp.weight = 0f;
                oLp.width = LayoutParams.MATCH_PARENT; oLp.weight = 0f;
                gapLp.width = 1; gapLp.height = ui.dp(4);
            }
            sizeRow.setLayoutParams(sLp);
            opRow.setLayoutParams(oLp);
            sliderSpacer.setLayoutParams(gapLp);
        }
        int maxW = Math.max(ui.dp(180), w - safeLeft - safeRight - ui.dp(20));
        LayoutParams lp = (LayoutParams) propertyCard.getLayoutParams();
        lp.width = Math.min(ui.dp(compactLandscape ? 560 : 460), maxW);
        int measuredBar = topShell.getVisibility() != GONE ? topShell.getMeasuredHeight() : 0;
        lp.leftMargin = safeLeft + ui.dp(10);
        lp.rightMargin = safeRight + ui.dp(10);
        lp.bottomMargin = safeBottom + ui.dp(10);
        lp.topMargin = computePropertyTopMargin(lp.gravity, measuredBar);
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        post(this::renderStage);
    }

    private GradientDrawable pillBg(int color, int strokeColor) {
        return SessionControls.glassShape(ui, color, strokeColor, 10);
    }

    private TextView label(String text, int sp, boolean bold, int color) {
        TextView tv = ui.text(text, sp, bold);
        tv.setTextColor(color);
        return tv;
    }

    private void addBarButton(LinearLayout parent, String title, int bgColor, int strokeColor, int textColor, Runnable click) {
        TextView btn = smallActionChip(title, bgColor, strokeColor, textColor, click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(44));
        lp.leftMargin = ui.dp(6);
        parent.addView(btn, lp);
    }

    private TextView smallActionChip(String title, int bgColor, int strokeColor, int textColor, Runnable click) {
        TextView btn = ui.action(title, textColor, click);
        btn.setTextSize(12);
        btn.setMinHeight(ui.dp(44));
        btn.setMinWidth(ui.dp(44));
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        btn.setBackground(pillBg(bgColor, strokeColor));
        SessionControls.bindPressScale(btn);
        return btn;
    }

    private FloatingKeymapStore.Widget findSelected() {
        if (selectedWidgetId == null) return null;
        for (FloatingKeymapStore.Widget w : workingWidgets) {
            if (w.id.equals(selectedWidgetId)) return w;
        }
        return null;
    }

    private void selectWidget(String id) {
        selectedWidgetId = id;
        FloatingKeymapStore.Widget sel = findSelected();
        if (sel == null) {
            propertyCard.setVisibility(GONE);
        } else {
            propertyCard.setVisibility(VISIBLE);
            updatePropertyBar(sel);
        }
        renderStage();
    }

    private void updatePropertyBar(FloatingKeymapStore.Widget sel) {
        updatingSliders = true;
        selectedTitleLabel.setText(sel.displayLabel(platform));
        boolean rebindable = sel.type == FloatingKeymapStore.WidgetType.SINGLE_KEY
                || sel.type == FloatingKeymapStore.WidgetType.COMBO_KEY;
        editBindingBtn.setVisibility(rebindable ? VISIBLE : GONE);
        sizeSeek.setProgress(Math.max(0, Math.min(sizeSeek.getMax(), sel.sizeDp - FloatingKeymapStore.MIN_SIZE_DP)));
        sizeValueLabel.setText(String.valueOf(sel.sizeDp));
        int pct = Math.max(20, Math.min(100, Math.round(sel.opacity * 100f)));
        opacitySeek.setProgress(pct - 20);
        opacityValueLabel.setText(String.format(java.util.Locale.ROOT, "%d%%", pct));
        // Dock property card near top if selected button is in bottom 36% of canvas so it never obscures it.
        LayoutParams lp = (LayoutParams) propertyCard.getLayoutParams();
        int targetGravity = (sel.normY > 0.64f ? Gravity.TOP : Gravity.BOTTOM) | Gravity.CENTER_HORIZONTAL;
        if (lp.gravity != targetGravity) {
            lp.gravity = targetGravity;
            int barH = topShell.getVisibility() != GONE ? topShell.getMeasuredHeight() : 0;
            lp.topMargin = computePropertyTopMargin(targetGravity, barH);
            propertyCard.setLayoutParams(lp);
        }
        updatingSliders = false;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void renderStage() {
        stage.removeAllViews();
        int sw = stage.getWidth();
        int sh = stage.getHeight();
        if (sw <= 0 || sh <= 0) return;
        int margin = ui.dp(6);
        float density = getResources().getDisplayMetrics().density;
        float fitScale = FloatingKeymapOverlay.computeFitScale(
                workingWidgets, sw, sh, density, store.globalScale(), margin);

        for (FloatingKeymapStore.Widget widget : workingWidgets) {
            boolean selected = widget.id.equals(selectedWidgetId);
            boolean isWheel = widget.type == FloatingKeymapStore.WidgetType.SCROLL_WHEEL;
            int baseDp = FloatingKeymapOverlay.effectiveBaseDp(widget, fitScale);
            int wPx = FloatingKeymapOverlay.widgetWidthPx(widget, baseDp, density);
            int hPx = FloatingKeymapOverlay.widgetHeightPx(widget, baseDp, density, sh);

            View node;
            if (isWheel) {
                node = new FloatingKeymapOverlay.FloatingWheelPill(getContext(), ui, widget.displayLabel(platform));
            } else {
                TextView tv = new TextView(getContext());
                tv.setGravity(Gravity.CENTER);
                tv.setTextColor(SessionControls.GLASS_TEXT_PRIMARY);
                tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                tv.setFontFeatureSettings("tnum");
                tv.setIncludeFontPadding(false);
                tv.setMaxLines(2);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setPadding(ui.dp(4), ui.dp(3), ui.dp(4), ui.dp(3));
                tv.setText(widget.displayLabel(platform));
                int maxSp = Math.max(8, Math.min(13, Math.round(baseDp * 0.30f)));
                int minSp = Math.max(7, Math.min(maxSp, Math.round(baseDp * 0.18f)));
                tv.setAutoSizeTextTypeUniformWithConfiguration(minSp, maxSp, 1, TypedValue.COMPLEX_UNIT_SP);
                node = tv;
            }
            int radiusDp = Math.round(Math.min(wPx, hPx) / (2f * getResources().getDisplayMetrics().density));
            GradientDrawable bg = ui.background(selected ? 0xE6182842 : SessionControls.GLASS_SURFACE_88, radiusDp);
            bg.setStroke(ui.dp(selected ? 2f : 0.9f), selected ? SessionControls.GLASS_ACCENT : SessionControls.GLASS_HAIRLINE_STRONG);
            node.setBackground(bg);
            node.setAlpha(widget.opacity);

            float x = clamp(widget.normX * sw - wPx / 2f, margin, Math.max(margin, sw - wPx - margin));
            float y = clamp(widget.normY * sh - hPx / 2f, margin, Math.max(margin, sh - hPx - margin));
            node.setTranslationX(x);
            node.setTranslationY(y);

            node.setOnTouchListener(new OnTouchListener() {
                int pointer = -1;
                float startRawX, startRawY, startTransX, startTransY;
                boolean moved;

                @Override public boolean onTouch(View v, MotionEvent event) {
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) {
                        pointer = event.getPointerId(0);
                        startRawX = event.getRawX();
                        startRawY = event.getRawY();
                        startTransX = v.getTranslationX();
                        startTransY = v.getTranslationY();
                        moved = false;
                        v.bringToFront();
                        return true;
                    }
                    if (pointer == -1) return true;
                    if (action == MotionEvent.ACTION_MOVE) {
                        int p = event.findPointerIndex(pointer);
                        if (p < 0) return true;
                        float rx = event.getRawX() + (event.getX(p) - event.getX());
                        float ry = event.getRawY() + (event.getY(p) - event.getY());
                        float dx = rx - startRawX;
                        float dy = ry - startRawY;
                        if (!moved && Math.hypot(dx, dy) <= ui.dp(4)) return true;
                        moved = true;
                        float nx = clamp(startTransX + dx, margin, Math.max(margin, sw - wPx - margin));
                        float ny = clamp(startTransY + dy, margin, Math.max(margin, sh - hPx - margin));
                        v.setTranslationX(nx);
                        v.setTranslationY(ny);
                        widget.normX = clamp((nx + wPx / 2f) / sw, 0.04f, 0.96f);
                        widget.normY = clamp((ny + hPx / 2f) / sh, 0.06f, 0.94f);
                        showCenterGuidesX = Math.abs(widget.normX - 0.5f) < 0.015f;
                        showCenterGuidesY = Math.abs(widget.normY - 0.5f) < 0.015f;
                        if (showCenterGuidesX) widget.normX = 0.5f;
                        if (showCenterGuidesY) widget.normY = 0.5f;
                        stage.invalidate();
                        if (!widget.id.equals(selectedWidgetId)) {
                            selectedWidgetId = widget.id;
                            propertyCard.setVisibility(VISIBLE);
                        }
                        updatePropertyBar(widget);
                        return true;
                    }
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                            || (action == MotionEvent.ACTION_POINTER_UP
                            && event.getPointerId(event.getActionIndex()) == pointer)) {
                        pointer = -1;
                        showCenterGuidesX = false;
                        showCenterGuidesY = false;
                        stage.invalidate();
                        selectWidget(widget.id);
                    }
                    return true;
                }
            });

            stage.addView(node, new FrameLayout.LayoutParams(wPx, hPx, Gravity.TOP | Gravity.LEFT));
        }
    }

    private float[] nextSpawnPoint() {
        float offset = ((addSpawnIndex++ % 5) - 2) * 0.05f;
        return new float[]{clamp(0.50f + offset, 0.20f, 0.80f), clamp(0.46f + offset * 0.6f, 0.24f, 0.72f)};
    }

    private void addAndSelect(FloatingKeymapStore.Widget widget) {
        if (workingWidgets.size() >= FloatingKeymapStore.MAX_WIDGETS_PER_PROFILE) return;
        workingWidgets.add(widget);
        selectWidget(widget.id);
    }

    private void promptRenameProfile() {
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("修改方案名称"));
        EditText input = dialogInput(dialog, profileName, L10n.tr("输入方案名称"));
        dialog.add(dialogPadding(input))
                .buttons(L10n.tr("取消"), L10n.tr("确定"), false, () -> {
                    String val = input.getText().toString().trim();
                    if (!val.isEmpty()) {
                        profileName = FloatingKeymapStore.truncateCodePoints(val, 32);
                        profileNameLabel.setText(profileName);
                    }
                })
                .show();
    }

    private void promptEditSelectedLabel() {
        FloatingKeymapStore.Widget sel = findSelected();
        if (sel == null) return;
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("自定义按钮文字"));
        EditText input = dialogInput(dialog, sel.label, sel.displayLabel(platform));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        dialog.add(dialogPadding(input))
                .buttons3(L10n.tr("取消"), L10n.tr("恢复默认"), L10n.tr("确定"), false, true, () -> {
                    sel.label = "";
                    updatePropertyBar(sel);
                    renderStage();
                    dialog.dismiss();
                }, () -> {
                    sel.label = FloatingKeymapStore.truncateCodePoints(input.getText().toString().trim(), 24);
                    updatePropertyBar(sel);
                    renderStage();
                })
                .show();
    }

    private void promptEditSelectedBinding() {
        FloatingKeymapStore.Widget sel = findSelected();
        if (sel == null) return;
        if (sel.type == FloatingKeymapStore.WidgetType.SINGLE_KEY) {
            showSingleKeyPicker(sel.key, entry -> {
                sel.key = entry.code;
                updatePropertyBar(sel);
                renderStage();
            });
        } else if (sel.type == FloatingKeymapStore.WidgetType.COMBO_KEY) {
            showComboBuilderDialog(sel);
        }
    }

    private void deleteSelectedWidget() {
        if (selectedWidgetId == null) return;
        workingWidgets.removeIf(w -> w.id.equals(selectedWidgetId));
        undoStack.clear();
        selectWidget(null);
    }

    private List<FloatingKeymapStore.Widget> snapshotWidgets() {
        List<FloatingKeymapStore.Widget> copy = new ArrayList<>(workingWidgets.size());
        for (FloatingKeymapStore.Widget w : workingWidgets) {
            copy.add(w.copy(false));
        }
        return copy;
    }

    private void pushUndoSnapshot(List<FloatingKeymapStore.Widget> snapshot) {
        while (undoStack.size() >= MAX_UNDO_STEPS) {
            undoStack.removeFirst();
        }
        undoStack.addLast(snapshot);
    }

    private void promptOrganizeMenu() {
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("整理布局"));
        dialog.iconOption("controls", L10n.tr("自动对齐"), false, false, this::runAutoAlign);
        dialog.iconOption("sliders", L10n.tr("统一按钮大小"), false, false, this::runUnifySizes);
        if (!undoStack.isEmpty()) {
            dialog.iconOption("history", L10n.tr("撤销上次整理"), false, false, this::runUndoOrganize);
        }
        dialog.buttons(L10n.tr("取消"), null, false, null).show();
    }

    private void runAutoAlign() {
        int sw = stage.getWidth();
        int sh = stage.getHeight();
        if (sw <= 0 || sh <= 0) {
            HudToast.show(getContext(), L10n.tr("画布未就绪，请稍后重试"));
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        float fitScale = FloatingKeymapOverlay.computeFitScale(
                workingWidgets, sw, sh, density, store.globalScale(), ui.dp(6));
        List<FloatingKeymapStore.Widget> before = snapshotWidgets();
        int changed = FloatingKeymapLayoutOps.autoAlign(workingWidgets, sw, sh, fitScale, density);
        if (changed > 0) {
            pushUndoSnapshot(before);
            renderStage();
            FloatingKeymapStore.Widget sel = findSelected();
            if (sel != null) updatePropertyBar(sel);
            HudToast.show(getContext(), L10n.format("已对齐 {0} 个按键", changed));
        } else {
            HudToast.show(getContext(), L10n.tr("当前布局已整齐，无需调整"));
        }
    }

    private void runUnifySizes() {
        int sw = stage.getWidth();
        int sh = stage.getHeight();
        if (sw <= 0 || sh <= 0) {
            HudToast.show(getContext(), L10n.tr("画布未就绪，请稍后重试"));
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        float fitScale = FloatingKeymapOverlay.computeFitScale(
                workingWidgets, sw, sh, density, store.globalScale(), ui.dp(6));
        List<FloatingKeymapStore.Widget> before = snapshotWidgets();
        int changed = FloatingKeymapLayoutOps.unifySizes(
                workingWidgets, selectedWidgetId, sw, sh, fitScale, density);
        if (changed > 0) {
            pushUndoSnapshot(before);
            renderStage();
            FloatingKeymapStore.Widget sel = findSelected();
            if (sel != null) updatePropertyBar(sel);
            HudToast.show(getContext(), L10n.format("已统一 {0} 个按键大小", changed));
        } else {
            HudToast.show(getContext(), L10n.tr("按键大小已一致，无需调整"));
        }
    }

    private void runUndoOrganize() {
        if (undoStack.isEmpty()) return;
        List<FloatingKeymapStore.Widget> restored = undoStack.removeLast();
        workingWidgets.clear();
        workingWidgets.addAll(restored);
        FloatingKeymapStore.Widget sel = findSelected();
        if (sel == null) {
            selectedWidgetId = null;
            propertyCard.setVisibility(GONE);
        } else {
            updatePropertyBar(sel);
        }
        renderStage();
        HudToast.show(getContext(), L10n.tr("已撤销上次整理"));
    }

    private void confirmClearAll() {
        if (workingWidgets.isEmpty()) return;
        ui.glassDialog(L10n.tr("清空当前画布？"))
                .message(L10n.tr("清空后点击“保存”才会覆盖当前方案，点击“取消”可放弃更改。"))
                .buttons(L10n.tr("取消"), L10n.tr("清空"), true, () -> {
                    workingWidgets.clear();
                    undoStack.clear();
                    selectWidget(null);
                })
                .show();
    }

    private void commitSave() {
        store.saveProfileWidgets(profileId, profileName, workingWidgets);
        store.setEnabled(true);
        listener.onSaved();
    }

    private void promptAddSingleKey() {
        showSingleKeyPicker(0, entry -> {
            float[] pos = nextSpawnPoint();
            addAndSelect(new FloatingKeymapStore.Widget(
                    UUID.randomUUID().toString(),
                    FloatingKeymapStore.WidgetType.SINGLE_KEY,
                    "",
                    entry.code,
                    null,
                    pos[0], pos[1],
                    FloatingKeymapStore.DEFAULT_SIZE_DP,
                    store.globalOpacity()));
        });
    }

    private void showSingleKeyPicker(int currentKey, java.util.function.Consumer<KeyCatalog.Entry> picked) {
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("选择按键"));
        LinearLayout root = ui.column();

        HorizontalScrollView catScroll = new HorizontalScrollView(getContext());
        catScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout catRow = ui.row();
        catScroll.addView(catRow);
        root.addView(catScroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(44)));
        ui.gap(root, 8);

        LinearLayout keyGrid = ui.column();
        root.addView(keyGrid, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        String[] cats = KeyCatalog.categoryTitles();
        TextView[] catTabs = new TextView[cats.length];

        java.util.function.IntConsumer selectCategory = catIndex -> {
            for (int i = 0; i < catTabs.length; i++) {
                boolean active = i == catIndex;
                catTabs[i].setTextColor(active ? Color.WHITE : SessionControls.GLASS_TEXT_SECONDARY);
                catTabs[i].setBackground(SessionControls.glassShape(ui,
                        active ? SessionControls.GLASS_ACCENT : SessionControls.GLASS_CONTROL,
                        active ? Color.TRANSPARENT : SessionControls.GLASS_HAIRLINE, 10));
            }
            keyGrid.removeAllViews();
            List<KeyCatalog.Entry> items = KeyCatalog.byCategory(catIndex);
            int cols = 4;
            for (int i = 0; i < items.size(); i += cols) {
                LinearLayout row = ui.row();
                for (int j = 0; j < cols; j++) {
                    int idx = i + j;
                    LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, ui.dp(44), 1f);
                    if (j > 0) cell.leftMargin = ui.dp(6);
                    if (idx >= items.size()) {
                        row.addView(new View(getContext()), cell);
                        continue;
                    }
                    KeyCatalog.Entry entry = items.get(idx);
                    boolean active = entry.code == currentKey;
                    TextView btn = ui.action(KeyCatalog.isModifier(entry.code)
                                    ? KeyCatalog.modifierName(entry.code, platform) : entry.shortLabel,
                            active ? Color.WHITE : SessionControls.GLASS_TEXT_PRIMARY,
                            () -> {
                                dialog.dismiss();
                                picked.accept(entry);
                            });
                    btn.setTextSize(12);
                    btn.setMinHeight(ui.dp(44));
                    btn.setSingleLine(true);
                    btn.setEllipsize(TextUtils.TruncateAt.END);
                    btn.setBackground(SessionControls.glassShape(ui,
                            active ? SessionControls.GLASS_ACCENT : SessionControls.GLASS_CONTROL,
                            active ? Color.TRANSPARENT : SessionControls.GLASS_HAIRLINE, 10));
                    SessionControls.bindPressScale(btn);
                    row.addView(btn, cell);
                }
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = ui.dp(6);
                keyGrid.addView(row, rlp);
            }
        };

        int initialCat = KeyCatalog.CATEGORY_CONTROL;
        for (KeyCatalog.Entry e : KeyCatalog.entries()) {
            if (e.code == currentKey) {
                initialCat = e.category;
                break;
            }
        }
        for (int i = 0; i < cats.length; i++) {
            final int cat = i;
            TextView tab = ui.action(cats[i], SessionControls.GLASS_TEXT_PRIMARY, () -> selectCategory.accept(cat));
            tab.setTextSize(12);
            tab.setMinHeight(ui.dp(40));
            tab.setSingleLine(true);
            tab.setPadding(ui.dp(12), 0, ui.dp(12), 0);
            SessionControls.bindPressScale(tab);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(40));
            if (i > 0) lp.leftMargin = ui.dp(6);
            catTabs[i] = tab;
            catRow.addView(tab, lp);
        }
        selectCategory.accept(initialCat);

        dialog.add(root)
                .buttons(L10n.tr("取消"), null, false, null)
                .show();
    }

    private void promptAddComboKey() {
        showComboBuilderDialog(null);
    }

    private void showComboBuilderDialog(FloatingKeymapStore.Widget existing) {
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr(existing == null ? "添加组合键" : "编辑组合键"));
        LinearLayout body = ui.column();

        final boolean[] modChecked = new boolean[4];
        if (existing != null) {
            for (int m : existing.modifiers) {
                for (int i = 0; i < 4; i++) {
                    if (KeyCatalog.MODIFIERS[i] == m) modChecked[i] = true;
                }
            }
        } else {
            modChecked[0] = true; // default Ctrl
        }
        final int[] chosenKey = {existing != null ? existing.key : 'C'};

        TextView preview = label("", 14, true, SessionControls.GLASS_ACCENT);

        EditText customLabel = dialogInput(dialog, existing == null ? "" : existing.label,
                L10n.tr("自定义按钮文字（留空自动生成）"));
        customLabel.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});

        TextView keyButton = ui.action("", SessionControls.GLASS_TEXT_PRIMARY, null);
        keyButton.setTextSize(13);
        keyButton.setMinHeight(ui.dp(44));
        keyButton.setSingleLine(true);
        keyButton.setEllipsize(TextUtils.TruncateAt.END);
        keyButton.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        keyButton.setBackground(SessionControls.glassShape(ui,
                SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE, 10));
        SessionControls.bindPressScale(keyButton);

        Runnable refreshPreview = () -> {
            List<Integer> mods = new ArrayList<>();
            for (int i = 0; i < 4; i++) if (modChecked[i]) mods.add(KeyCatalog.MODIFIERS[i]);
            int[] arr = mods.stream().mapToInt(Integer::intValue).toArray();
            String chord = KeyCatalog.chordLabel(chosenKey[0], arr, platform);
            preview.setText(chord.isEmpty() ? L10n.tr("请至少选择一个修饰键或主按键") : chord);
            keyButton.setText(chosenKey[0] == 0 ? L10n.tr("主按键：无（仅修饰键）")
                    : L10n.tr("主按键：") + KeyCatalog.fullKeyLabel(chosenKey[0], platform));
        };

        LinearLayout modRow = ui.row();
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            CheckBox cb = dialog.checkBox(KeyCatalog.modifierName(KeyCatalog.MODIFIERS[i], platform), modChecked[i]);
            cb.setTextSize(12);
            cb.setOnCheckedChangeListener((b, checked) -> {
                modChecked[idx] = checked;
                refreshPreview.run();
            });
            modRow.addView(cb, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        }

        LinearLayout keyRow = ui.row();
        keyButton.setOnClickListener(v -> showSingleKeyPicker(chosenKey[0], entry -> {
            chosenKey[0] = entry.code;
            refreshPreview.run();
        }));
        keyRow.addView(keyButton, new LinearLayout.LayoutParams(0, ui.dp(44), 1f));
        TextView clearKeyBtn = ui.action(L10n.tr("仅修饰键"), SessionControls.GLASS_TEXT_SECONDARY, () -> {
            chosenKey[0] = 0;
            refreshPreview.run();
        });
        clearKeyBtn.setTextSize(12);
        clearKeyBtn.setMinHeight(ui.dp(44));
        clearKeyBtn.setSingleLine(true);
        clearKeyBtn.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        SessionControls.bindPressScale(clearKeyBtn);
        keyRow.addView(clearKeyBtn);

        body.addView(label(L10n.tr("修饰键"), 12, false, SessionControls.GLASS_TEXT_SECONDARY));
        body.addView(modRow);
        ui.gap(body, 8);
        body.addView(keyRow);
        ui.gap(body, 10);
        body.addView(customLabel, ui.size(-1, 44));
        ui.gap(body, 8);
        body.addView(preview);
        refreshPreview.run();

        dialog.add(body)
                .buttonsKeepOpen(L10n.tr("取消"), L10n.tr("确定"), false, () -> {
                    List<Integer> mods = new ArrayList<>();
                    for (int i = 0; i < 4; i++) if (modChecked[i]) mods.add(KeyCatalog.MODIFIERS[i]);
                    int[] arr = KeyCatalog.normalizeModifiers(mods.stream().mapToInt(Integer::intValue).toArray());
                    if (arr.length == 0 && chosenKey[0] == 0) return;
                    String lbl = customLabel.getText().toString().trim();
                    if (existing != null) {
                        existing.modifiers = arr;
                        existing.key = chosenKey[0];
                        existing.label = lbl;
                        updatePropertyBar(existing);
                        renderStage();
                    } else {
                        float[] pos = nextSpawnPoint();
                        addAndSelect(new FloatingKeymapStore.Widget(
                                UUID.randomUUID().toString(),
                                FloatingKeymapStore.WidgetType.COMBO_KEY,
                                lbl,
                                chosenKey[0],
                                arr,
                                pos[0], pos[1],
                                50,
                                store.globalOpacity()));
                    }
                    dialog.dismiss();
                })
                .show();
    }

    private void promptAddMouseOrAction() {
        String[] titles = {
                L10n.tr("鼠标左键（支持按住拖拽）"),
                L10n.tr("鼠标右键（支持按住拖拽）"),
                L10n.tr("鼠标中键（支持按住拖拽）"),
                L10n.tr("滚轮条（上下滑动滚动 / 点按微调）"),
                L10n.tr("粘贴板（单击同步粘贴 / 长按编辑）"),
                L10n.tr("打开操作侧边栏"),
                L10n.tr("展开/收起底部键盘")
        };
        FloatingKeymapStore.WidgetType[] types = {
                FloatingKeymapStore.WidgetType.MOUSE_LEFT,
                FloatingKeymapStore.WidgetType.MOUSE_RIGHT,
                FloatingKeymapStore.WidgetType.MOUSE_MIDDLE,
                FloatingKeymapStore.WidgetType.SCROLL_WHEEL,
                FloatingKeymapStore.WidgetType.ACTION_CLIPBOARD,
                FloatingKeymapStore.WidgetType.ACTION_DRAWER,
                FloatingKeymapStore.WidgetType.ACTION_KEYBOARD
        };
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("添加鼠标或快捷功能"));
        for (int i = 0; i < titles.length; i++) {
            final FloatingKeymapStore.WidgetType type = types[i];
            dialog.option(titles[i], false, false, () -> {
                float[] pos = nextSpawnPoint();
                addAndSelect(new FloatingKeymapStore.Widget(
                        UUID.randomUUID().toString(),
                        type,
                        "",
                        0,
                        null,
                        pos[0], pos[1],
                        FloatingKeymapStore.DEFAULT_SIZE_DP,
                        store.globalOpacity()));
            });
        }
        dialog.buttons(L10n.tr("取消"), null, false, null).show();
    }

    private EditText dialogInput(MobileUi.GlassDialog dialog, String initial, String hint) {
        EditText v = dialog.input(hint, InputType.TYPE_CLASS_TEXT);
        v.setText(initial);
        v.setFilters(new InputFilter[]{new InputFilter.LengthFilter(32)});
        if (!initial.isEmpty()) v.setSelection(initial.length());
        return v;
    }

    private LinearLayout dialogPadding(EditText input) {
        LinearLayout box = ui.column();
        box.setPadding(0, ui.dp(6), 0, 0);
        box.addView(input, ui.size(-1, 46));
        return box;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
