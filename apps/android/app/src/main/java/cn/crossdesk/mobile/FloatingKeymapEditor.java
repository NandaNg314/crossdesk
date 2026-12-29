package cn.crossdesk.mobile;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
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

    private final List<FloatingKeymapStore.Widget> workingWidgets = new ArrayList<>();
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
                ui, SessionControls.GLASS_SURFACE_92, SessionControls.GLASS_HAIRLINE, 14));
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

        // Size slider row（独立成行，390dp 竖屏与平板横屏均不拥挤）
        LinearLayout sizeRow = ui.row();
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
        propertyCard.addView(sizeRow);

        ui.gap(propertyCard, 4);

        // Opacity slider row
        LinearLayout opRow = ui.row();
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
        propertyCard.addView(opRow);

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
            int targetTopMargin = barHeight + ui.dp(8);
            LayoutParams propLp = (LayoutParams) propertyCard.getLayoutParams();
            if (propLp.topMargin != targetTopMargin) {
                propLp.topMargin = targetTopMargin;
                propertyCard.post(propertyCard::requestLayout);
            }
        });

        renderStage();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int maxW = Math.max(ui.dp(180), MeasureSpec.getSize(widthSpec) - ui.dp(20));
        LayoutParams lp = (LayoutParams) propertyCard.getLayoutParams();
        lp.width = Math.min(ui.dp(460), maxW);
        // 顶部工具条高度随字号与内容变化，属性卡片避让使用实测高度 + 8dp。
        int measuredBar = topShell.getVisibility() != GONE ? topShell.getMeasuredHeight() : 0;
        int topMargin = (measuredBar > 0 ? measuredBar : ui.dp(60)) + ui.dp(8);
        if (lp.topMargin != topMargin) lp.topMargin = topMargin;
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
        EditText input = dialogInput(profileName, L10n.tr("输入方案名称"));
        LinearLayout box = dialogPadding(input);
        new AlertDialog.Builder(getContext())
                .setTitle(L10n.tr("修改方案名称"))
                .setView(box)
                .setNegativeButton(L10n.tr("取消"), null)
                .setPositiveButton(L10n.tr("确定"), (d, w) -> {
                    String val = input.getText().toString().trim();
                    if (!val.isEmpty()) {
                        profileName = FloatingKeymapStore.truncateCodePoints(val, 32);
                        profileNameLabel.setText(profileName);
                    }
                }).show();
    }

    private void promptEditSelectedLabel() {
        FloatingKeymapStore.Widget sel = findSelected();
        if (sel == null) return;
        EditText input = dialogInput(sel.label, sel.displayLabel(platform));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        LinearLayout box = dialogPadding(input);
        new AlertDialog.Builder(getContext())
                .setTitle(L10n.tr("自定义按钮文字"))
                .setView(box)
                .setNegativeButton(L10n.tr("取消"), null)
                .setNeutralButton(L10n.tr("恢复默认"), (d, w) -> {
                    sel.label = "";
                    updatePropertyBar(sel);
                    renderStage();
                })
                .setPositiveButton(L10n.tr("确定"), (d, w) -> {
                    sel.label = FloatingKeymapStore.truncateCodePoints(input.getText().toString().trim(), 24);
                    updatePropertyBar(sel);
                    renderStage();
                }).show();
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
        selectWidget(null);
    }

    private void confirmClearAll() {
        if (workingWidgets.isEmpty()) return;
        new AlertDialog.Builder(getContext())
                .setTitle(L10n.tr("清空当前画布？"))
                .setMessage(L10n.tr("清空后点击“保存”才会覆盖当前方案，点击“取消”可放弃更改。"))
                .setNegativeButton(L10n.tr("取消"), null)
                .setPositiveButton(L10n.tr("清空"), (d, w) -> {
                    workingWidgets.clear();
                    selectWidget(null);
                }).show();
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
        AlertDialog[] holder = new AlertDialog[1];
        LinearLayout root = ui.column();
        root.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(8));

        HorizontalScrollView catScroll = new HorizontalScrollView(getContext());
        catScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout catRow = ui.row();
        catScroll.addView(catRow);
        root.addView(catScroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(44)));
        ui.gap(root, 8);

        ScrollView keyScroll = new ScrollView(getContext());
        keyScroll.setVerticalScrollBarEnabled(false);
        LinearLayout keyGrid = ui.column();
        keyScroll.addView(keyGrid);
        root.addView(keyScroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(240)));

        String[] cats = KeyCatalog.categoryTitles();
        TextView[] catTabs = new TextView[cats.length];

        java.util.function.IntConsumer selectCategory = catIndex -> {
            for (int i = 0; i < catTabs.length; i++) {
                boolean active = i == catIndex;
                catTabs[i].setTextColor(active ? Color.WHITE : ui.ink);
                catTabs[i].setBackground(ui.background(active ? ui.primaryFill : ui.control, 10));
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
                            active ? Color.WHITE : ui.ink,
                            () -> {
                                if (holder[0] != null) holder[0].dismiss();
                                picked.accept(entry);
                            });
                    btn.setTextSize(12);
                    btn.setMinHeight(ui.dp(44));
                    btn.setSingleLine(true);
                    btn.setEllipsize(TextUtils.TruncateAt.END);
                    btn.setBackground(ui.background(active ? ui.primaryFill : ui.control, 10));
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
            TextView tab = ui.action(cats[i], ui.ink, () -> selectCategory.accept(cat));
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

        holder[0] = new AlertDialog.Builder(getContext())
                .setTitle(L10n.tr("选择按键"))
                .setView(root)
                .setNegativeButton(L10n.tr("取消"), null)
                .show();
    }

    private void promptAddComboKey() {
        showComboBuilderDialog(null);
    }

    private void showComboBuilderDialog(FloatingKeymapStore.Widget existing) {
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), ui.dp(6));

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

        TextView preview = ui.text("", 14, true);
        preview.setTextColor(ui.blue);

        EditText customLabel = dialogInput(existing == null ? "" : existing.label, L10n.tr("自定义按钮文字（留空自动生成）"));
        customLabel.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});

        TextView keyButton = ui.action("", ui.ink, null);
        keyButton.setTextSize(13);
        keyButton.setMinHeight(ui.dp(44));
        keyButton.setSingleLine(true);
        keyButton.setEllipsize(TextUtils.TruncateAt.END);
        keyButton.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        keyButton.setBackground(ui.background(ui.control, 10));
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
            CheckBox cb = new CheckBox(getContext());
            cb.setText(KeyCatalog.modifierName(KeyCatalog.MODIFIERS[i], platform));
            cb.setTextSize(12);
            cb.setChecked(modChecked[i]);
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
        TextView clearKeyBtn = ui.action(L10n.tr("仅修饰键"), ui.secondary, () -> {
            chosenKey[0] = 0;
            refreshPreview.run();
        });
        clearKeyBtn.setTextSize(12);
        clearKeyBtn.setMinHeight(ui.dp(44));
        clearKeyBtn.setSingleLine(true);
        clearKeyBtn.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        SessionControls.bindPressScale(clearKeyBtn);
        keyRow.addView(clearKeyBtn);

        body.addView(ui.text(L10n.tr("修饰键"), 12, false));
        body.addView(modRow);
        ui.gap(body, 8);
        body.addView(keyRow);
        ui.gap(body, 10);
        body.addView(customLabel, ui.size(-1, 44));
        ui.gap(body, 8);
        body.addView(preview);
        refreshPreview.run();

        ScrollView scroll = new ScrollView(getContext());
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(body);

        AlertDialog dialog = new AlertDialog.Builder(getContext())
                .setTitle(L10n.tr(existing == null ? "添加组合键" : "编辑组合键"))
                .setView(scroll)
                .setNegativeButton(L10n.tr("取消"), null)
                .setPositiveButton(L10n.tr("确定"), null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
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
        });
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
        new AlertDialog.Builder(getContext())
                .setTitle(L10n.tr("添加鼠标或快捷功能"))
                .setItems(titles, (d, which) -> {
                    float[] pos = nextSpawnPoint();
                    addAndSelect(new FloatingKeymapStore.Widget(
                            UUID.randomUUID().toString(),
                            types[which],
                            "",
                            0,
                            null,
                            pos[0], pos[1],
                            FloatingKeymapStore.DEFAULT_SIZE_DP,
                            store.globalOpacity()));
                })
                .setNegativeButton(L10n.tr("取消"), null)
                .show();
    }

    private EditText dialogInput(String initial, String hint) {
        EditText v = new EditText(getContext());
        v.setSingleLine(true);
        v.setInputType(InputType.TYPE_CLASS_TEXT);
        v.setText(initial);
        v.setHint(hint);
        v.setTextSize(15);
        v.setTextColor(ui.ink);
        v.setHintTextColor(ui.secondary);
        v.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        v.setBackground(ui.background(ui.input, 10));
        v.setFilters(new InputFilter[]{new InputFilter.LengthFilter(32)});
        if (!initial.isEmpty()) v.setSelection(initial.length());
        return v;
    }

    private LinearLayout dialogPadding(EditText input) {
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(4));
        box.addView(input, ui.size(-1, 46));
        return box;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
