package cn.crossdesk.mobile;

import android.app.AlertDialog;
import android.content.Context;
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
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Multi-column responsive shortcut grid embedded inside the 3-tab bottom keyboard.
 * Supports +Add (up to 64 shortcuts) and inline Edit mode (delete badge, reorder, edit, reset).
 */
final class RemoteShortcutPanel {
    private final Context context;
    private final MobileUi ui;
    final RemoteShortcuts store;
    private final Consumer<RemoteShortcuts.Item> send;
    private final Runnable changed;
    private String platform = "windows";
    private boolean editing;
    private AlertDialog activeDialog;

    RemoteShortcutPanel(Context context, MobileUi ui, Consumer<RemoteShortcuts.Item> send, Runnable changed) {
        this.context = context;
        this.ui = ui;
        this.send = send;
        this.changed = changed;
        this.store = new RemoteShortcuts(context);
    }

    void platform(String value) {
        String next = RemoteShortcuts.platform(value);
        if (!platform.equals(next)) {
            platform = next;
            changed.run();
        }
    }

    boolean isEditing() { return editing; }

    void setEditing(boolean value) {
        if (editing == value) return;
        editing = value;
        changed.run();
    }

    void close() {
        editing = false;
        if (activeDialog != null) {
            activeDialog.dismiss();
            activeDialog = null;
        }
    }

    private boolean dark() {
        // Remote desktop canvas is always dark; keep shortcut cards dark even under a light system theme.
        return true;
    }

    private int columnsForWidth(int widthPx) {
        if (widthPx >= ui.dp(860)) return 6;
        if (widthPx >= ui.dp(540)) return 5;
        if (widthPx >= ui.dp(370)) return 4;
        return 3;
    }

    View create(int containerWidthPx) {
        int cols = columnsForWidth(containerWidthPx > 0 ? containerWidthPx : ui.dp(390));
        List<RemoteShortcuts.Item> items = store.list(platform);

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout grid = ui.column();
        grid.setPadding(ui.dp(4), ui.dp(2), ui.dp(4), ui.dp(6));
        scroll.addView(grid, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        if (items.isEmpty()) {
            TextView empty = ui.text(L10n.tr("暂无快捷键，点击右上角“+ 添加”或“还原”"), 13, false);
            empty.setTextColor(SessionControls.GLASS_TEXT_SECONDARY);
            empty.setGravity(Gravity.CENTER);
            grid.addView(empty, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(120)));
            return scroll;
        }

        int cardBgColor = SessionControls.GLASS_CARD_ALT;
        int cardStrokeColor = SessionControls.GLASS_HAIRLINE;
        int comboColor = SessionControls.GLASS_TEXT_PRIMARY;
        int labelColor = SessionControls.GLASS_TEXT_SECONDARY;

        for (int i = 0; i < items.size(); i += cols) {
            LinearLayout row = ui.row();
            for (int c = 0; c < cols; c++) {
                int idx = i + c;
                LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(
                        0, ui.dp(editing ? 68 : 56), 1f);
                cellLp.setMargins(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
                if (idx >= items.size()) {
                    row.addView(new View(context), cellLp);
                    continue;
                }
                RemoteShortcuts.Item item = items.get(idx);
                FrameLayout cardWrap = new FrameLayout(context);
                GradientDrawable bg = SessionControls.glassShape(
                        ui, cardBgColor, editing ? SessionControls.GLASS_ACCENT_STROKE : cardStrokeColor, 12);
                cardWrap.setBackground(bg);
                SessionControls.bindPressScale(cardWrap);

                LinearLayout content = ui.column();
                content.setGravity(Gravity.CENTER);
                content.setPadding(ui.dp(5), ui.dp(4), ui.dp(5), ui.dp(editing ? 20 : 4));

                TextView comboView = new TextView(context);
                comboView.setText(item.chord(platform));
                comboView.setTextColor(comboColor);
                comboView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                comboView.setFontFeatureSettings("tnum");
                comboView.setGravity(Gravity.CENTER);
                comboView.setSingleLine(true);
                comboView.setEllipsize(TextUtils.TruncateAt.END);
                comboView.setIncludeFontPadding(false);
                comboView.setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, TypedValue.COMPLEX_UNIT_SP);
                content.addView(comboView, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(18)));

                ui.gap(content, 2);

                TextView titleView = ui.text(item.title(), 11, false);
                titleView.setTextColor(labelColor);
                titleView.setGravity(Gravity.CENTER);
                titleView.setSingleLine(true);
                titleView.setEllipsize(TextUtils.TruncateAt.END);
                content.addView(titleView, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

                cardWrap.addView(content, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

                cardWrap.setContentDescription(item.title() + ", " + item.chord(platform));
                cardWrap.setClickable(true);
                cardWrap.setFocusable(true);

                if (editing) {
                    cardWrap.setOnClickListener(v -> {
                        if (!item.service && !item.lockScreen) {
                            openEditorDialog(item);
                        }
                    });
                    // Top-right red (-) delete badge
                    FrameLayout delBadge = new FrameLayout(context);
                    delBadge.setBackground(ui.background(SessionControls.GLASS_RED, 10));
                    delBadge.setContentDescription(L10n.tr("删除") + " " + item.title());
                    delBadge.addView(ui.icon("minus", Color.WHITE),
                            new FrameLayout.LayoutParams(ui.dp(12), ui.dp(12), Gravity.CENTER));
                    delBadge.setClickable(true);
                    delBadge.setFocusable(true);
                    SessionControls.bindPressScale(delBadge);
                    delBadge.setOnClickListener(v -> {
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        store.deleteItem(item.id);
                        changed.run();
                    });
                    FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
                            ui.dp(20), ui.dp(20), Gravity.TOP | Gravity.END);
                    badgeLp.setMargins(0, ui.dp(2), ui.dp(2), 0);
                    cardWrap.addView(delBadge, badgeLp);

                    // Bottom left/right reorder controls
                    LinearLayout moveBar = ui.row();
                    moveBar.setGravity(Gravity.CENTER);
                    FrameLayout moveLeft = createMoveButton(true, idx > 0, () -> {
                        store.moveItem(item.id, -1, platform);
                        changed.run();
                    });
                    FrameLayout moveRight = createMoveButton(false, idx + 1 < items.size(), () -> {
                        store.moveItem(item.id, 1, platform);
                        changed.run();
                    });
                    moveBar.addView(moveLeft, new LinearLayout.LayoutParams(0, ui.dp(20), 1f));
                    moveBar.addView(moveRight, new LinearLayout.LayoutParams(0, ui.dp(20), 1f));
                    cardWrap.addView(moveBar, new FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT, ui.dp(20), Gravity.BOTTOM));
                } else {
                    cardWrap.setOnClickListener(v -> {
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        send.accept(item);
                    });
                    cardWrap.setOnLongClickListener(v -> {
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        setEditing(true);
                        return true;
                    });
                }

                row.addView(cardWrap, cellLp);
            }
            grid.addView(row);
        }
        return scroll;
    }

    private FrameLayout createMoveButton(boolean left, boolean enabled, Runnable click) {
        FrameLayout box = new FrameLayout(context);
        box.setContentDescription(left ? L10n.tr("前移") : L10n.tr("后移"));
        box.setEnabled(enabled);
        box.setAlpha(enabled ? 0.9f : 0.25f);
        box.addView(ui.icon(left ? "chevron_left" : "chevron_right", SessionControls.GLASS_ICON_MUTED),
                new FrameLayout.LayoutParams(ui.dp(13), ui.dp(13), Gravity.CENTER));
        if (enabled) {
            box.setClickable(true);
            SessionControls.bindPressScale(box);
            box.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                click.run();
            });
        }
        return box;
    }

    void openAddDialog() {
        openEditorDialog(null);
    }

    void promptResetDefaults() {
        activeDialog = new AlertDialog.Builder(context)
                .setTitle(L10n.tr("还原默认快捷键？"))
                .setMessage(L10n.tr("将恢复初始预设列表，自定义添加或排序更改将被重置。"))
                .setNegativeButton(L10n.tr("取消"), null)
                .setPositiveButton(L10n.tr("还原"), (d, w) -> {
                    store.resetDefaults();
                    editing = false;
                    changed.run();
                })
                .show();
    }

    private void openEditorDialog(RemoteShortcuts.Item existing) {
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
            modChecked[0] = true;
        }
        final int[] chosenKey = {existing != null ? existing.key : 'K'};

        EditText nameInput = new EditText(context);
        nameInput.setSingleLine(true);
        nameInput.setInputType(InputType.TYPE_CLASS_TEXT);
        nameInput.setText(existing == null ? "" : existing.title());
        nameInput.setHint(L10n.tr("快捷键名称（如：终端粘贴）"));
        nameInput.setTextSize(15);
        nameInput.setTextColor(ui.ink);
        nameInput.setHintTextColor(ui.secondary);
        nameInput.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        nameInput.setBackground(ui.background(ui.input, 10));
        nameInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(32)});

        TextView preview = ui.text("", 14, true);
        preview.setTextColor(ui.blue);

        TextView errorLabel = ui.text("", 12, false);
        errorLabel.setTextColor(ui.red);

        TextView keyPickerBtn = ui.action("", ui.ink, null);
        keyPickerBtn.setTextSize(13);
        keyPickerBtn.setMinHeight(ui.dp(44));
        keyPickerBtn.setSingleLine(true);
        keyPickerBtn.setEllipsize(TextUtils.TruncateAt.END);
        keyPickerBtn.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        keyPickerBtn.setBackground(ui.background(ui.control, 10));
        SessionControls.bindPressScale(keyPickerBtn);

        Runnable updatePreview = () -> {
            List<Integer> mods = new ArrayList<>();
            for (int i = 0; i < 4; i++) if (modChecked[i]) mods.add(KeyCatalog.MODIFIERS[i]);
            int[] arr = mods.stream().mapToInt(Integer::intValue).toArray();
            String chord = KeyCatalog.chordLabel(chosenKey[0], arr, platform);
            preview.setText(chord.isEmpty() ? L10n.tr("请至少选择一个修饰键或主按键") : chord);
            keyPickerBtn.setText(chosenKey[0] == 0 ? L10n.tr("主按键：无（仅修饰键）")
                    : L10n.tr("主按键：") + KeyCatalog.fullKeyLabel(chosenKey[0], platform));
        };

        LinearLayout modRow = ui.row();
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            CheckBox cb = new CheckBox(context);
            cb.setText(KeyCatalog.modifierName(KeyCatalog.MODIFIERS[i], platform));
            cb.setTextSize(12);
            cb.setChecked(modChecked[i]);
            cb.setOnCheckedChangeListener((b, checked) -> {
                modChecked[idx] = checked;
                updatePreview.run();
            });
            modRow.addView(cb, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }

        LinearLayout keyRow = ui.row();
        keyPickerBtn.setOnClickListener(v -> showKeyCatalogPicker(chosenKey[0], entry -> {
            chosenKey[0] = entry.code;
            updatePreview.run();
        }));
        keyRow.addView(keyPickerBtn, new LinearLayout.LayoutParams(0, ui.dp(44), 1f));
        TextView modOnlyBtn = ui.action(L10n.tr("仅修饰键"), ui.secondary, () -> {
            chosenKey[0] = 0;
            updatePreview.run();
        });
        modOnlyBtn.setTextSize(12);
        modOnlyBtn.setMinHeight(ui.dp(44));
        modOnlyBtn.setSingleLine(true);
        modOnlyBtn.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        SessionControls.bindPressScale(modOnlyBtn);
        keyRow.addView(modOnlyBtn);

        body.addView(nameInput, ui.size(-1, 46));
        ui.gap(body, 10);
        body.addView(ui.text(L10n.tr("修饰键"), 12, false));
        body.addView(modRow);
        ui.gap(body, 8);
        body.addView(keyRow);
        ui.gap(body, 8);
        body.addView(preview);
        body.addView(errorLabel);
        updatePreview.run();

        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(body);

        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(L10n.tr(existing == null ? "添加快捷键" : "编辑快捷键"))
                .setView(scroll)
                .setNegativeButton(L10n.tr("取消"), null)
                .setPositiveButton(L10n.tr("保存"), null)
                .show();
        activeDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (activeDialog == dialog) activeDialog = null;
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            List<Integer> mods = new ArrayList<>();
            for (int i = 0; i < 4; i++) if (modChecked[i]) mods.add(KeyCatalog.MODIFIERS[i]);
            int[] arr = mods.stream().mapToInt(Integer::intValue).toArray();
            String err = existing == null
                    ? store.addCustom(nameInput.getText().toString(), chosenKey[0], arr)
                    : store.updateItem(existing.id, nameInput.getText().toString(), chosenKey[0], arr);
            if (!err.isEmpty()) {
                errorLabel.setText(err);
                return;
            }
            dialog.dismiss();
            changed.run();
        });
    }

    private void showKeyCatalogPicker(int currentKey, Consumer<KeyCatalog.Entry> picked) {
        AlertDialog[] holder = new AlertDialog[1];
        LinearLayout root = ui.column();
        root.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(8));

        HorizontalScrollView catScroll = new HorizontalScrollView(context);
        catScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout catRow = ui.row();
        catScroll.addView(catRow);
        root.addView(catScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(44)));
        ui.gap(root, 8);

        ScrollView keyScroll = new ScrollView(context);
        keyScroll.setVerticalScrollBarEnabled(false);
        LinearLayout keyGrid = ui.column();
        keyScroll.addView(keyGrid);
        root.addView(keyScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(240)));

        String[] cats = KeyCatalog.categoryTitles();
        TextView[] catTabs = new TextView[cats.length];

        java.util.function.IntConsumer selectCat = catIndex -> {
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
                        row.addView(new View(context), cell);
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
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = ui.dp(6);
                keyGrid.addView(row, rlp);
            }
        };

        int initialCat = KeyCatalog.CATEGORY_LETTER;
        for (KeyCatalog.Entry e : KeyCatalog.entries()) {
            if (e.code == currentKey) {
                initialCat = e.category;
                break;
            }
        }
        for (int i = 0; i < cats.length; i++) {
            final int cat = i;
            TextView tab = ui.action(cats[i], ui.ink, () -> selectCat.accept(cat));
            tab.setTextSize(12);
            tab.setMinHeight(ui.dp(40));
            tab.setSingleLine(true);
            tab.setPadding(ui.dp(12), 0, ui.dp(12), 0);
            SessionControls.bindPressScale(tab);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(40));
            if (i > 0) lp.leftMargin = ui.dp(6);
            catTabs[i] = tab;
            catRow.addView(tab, lp);
        }
        selectCat.accept(initialCat);

        holder[0] = new AlertDialog.Builder(context)
                .setTitle(L10n.tr("选择按键"))
                .setView(root)
                .setNegativeButton(L10n.tr("取消"), null)
                .show();
    }
}
