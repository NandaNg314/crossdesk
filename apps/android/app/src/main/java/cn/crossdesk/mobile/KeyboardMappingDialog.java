package cn.crossdesk.mobile;

import android.app.Activity;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import static cn.crossdesk.mobile.L10n.tr;

/** Edits an isolated draft. Cancel never changes an active hardware keyboard. */
final class KeyboardMappingDialog {
    private final Activity context;
    private final MobileUi ui;
    private final SharedPreferences prefs;
    private final String platformKey, deviceKey;
    private final boolean mac;
    private final Runnable saved;
    private final LinearLayout content;
    private final MobileUi.GlassDialog dialog;
    private final boolean device, swap;
    private boolean reset;
    private JSONObject draft;

    KeyboardMappingDialog(Activity context, SharedPreferences prefs, String platformKey,
                          String deviceKey, boolean mac, boolean swap, Runnable saved) {
        this.context = context;
        this.ui = new MobileUi(context);
        this.prefs = prefs;
        this.platformKey = platformKey;
        this.deviceKey = deviceKey;
        this.mac = mac;
        this.swap = swap;
        this.saved = saved;
        device = prefs.contains(deviceKey);
        content = ui.column();
        dialog = ui.glassDialog(tr("按键映射"));
        dialog.add(content)
                .buttons3(tr("取消"), tr("恢复默认"), tr("保存"), false, false,
                        () -> load(true), () -> {
                            SharedPreferences.Editor editor = prefs.edit();
                            if (reset) editor.remove(deviceKey);
                            else editor.putString(device ? deviceKey : platformKey, draft.optString("profile"));
                            editor.apply();
                            saved.run();
                            dialog.dismiss();
                        });
    }

    static JSONObject model(String profile, boolean mac, boolean swap, String op, int row, int index) {
        try {
            JSONObject request = new JSONObject().put("profile", profile == null ? "" : profile).put("mac", mac)
                    .put("swap", swap).put("op", op == null ? "" : op).put("row", row).put("index", index);
            String response = NativeSession.keyboardMapping(request.toString());
            if (response == null || response.isEmpty()) return new JSONObject();
            return new JSONObject(response);
        } catch (JSONException | RuntimeException error) {
            return new JSONObject();
        }
    }

    static int modifiers(KeyEvent event) {
        return (event.isCtrlPressed() ? 1 : 0) | (event.isShiftPressed() ? 2 : 0)
                | (event.isAltPressed() ? 4 : 0) | (event.isMetaPressed() ? 8 : 0);
    }

    void show() {
        dialog.show();
        load(false);
    }

    private void load(boolean restore) {
        String platform = prefs.getString(platformKey, "");
        String profile = restore ? (device ? platform : "@plain") : prefs.getString(deviceKey, platform);
        reset = restore && device;
        draft = model(profile, mac, swap, "", -1, -1);
        if (!draft.has("selected") && !profile.isEmpty()) {
            // A stale/corrupt saved profile must not leave the dialog permanently unusable.
            profile = "";
            reset = device;
            draft = model("", mac, swap, "", -1, -1);
        }
        render();
    }

    private void change(String op, int row, int index) {
        if (op.equals("preset") && index == 3) return;
        JSONObject next = model(draft.optString("profile"), mac, swap, op, row, index);
        if (!next.has("selected")) {
            HudToast.show(context, tr("保存失败，请重试"));
        } else {
            draft = next;
            reset = false;
        }
        render();
    }

    private TextView text(String value) {
        TextView tv = ui.text(value, 14, false);
        tv.setTextColor(SessionControls.GLASS_TEXT_PRIMARY);
        return tv;
    }

    private void picker(String label, String op, int row, int selected, String... values) {
        Spinner picker = new Spinner(context, Spinner.MODE_DROPDOWN);
        picker.setPrompt(label);
        picker.setPopupBackgroundDrawable(SessionControls.glassShape(ui,
                SessionControls.GLASS_CARD, SessionControls.GLASS_HAIRLINE_STRONG, 12));
        picker.setBackground(SessionControls.glassShape(ui,
                SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE, 10));
        picker.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(context, android.R.layout.simple_spinner_item, values) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(SessionControls.GLASS_TEXT_PRIMARY);
                tv.setTextSize(14);
                tv.setSingleLine(true);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                return tv;
            }
            @Override public View getDropDownView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getDropDownView(position, convertView, parent);
                tv.setTextColor(SessionControls.GLASS_TEXT_PRIMARY);
                tv.setTextSize(14);
                tv.setMinHeight(ui.dp(44));
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8));
                tv.setBackgroundColor(position == selected
                        ? SessionControls.GLASS_ACCENT_SOFT : SessionControls.GLASS_CARD);
                return tv;
            }
        };
        picker.setAdapter(adapter);
        picker.setSelection(selected);
        LinearLayout line = ui.row();
        line.setMinimumHeight(ui.dp(48));
        line.setPadding(0, ui.dp(4), 0, ui.dp(4));
        line.addView(text(label), new LinearLayout.LayoutParams(0, -2, 2));
        line.addView(picker, new LinearLayout.LayoutParams(0, ui.dp(42), 3));
        content.addView(line);
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onNothingSelected(AdapterView<?> parent) {}
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (pos != selected && line.getParent() == content) change(op, row, pos);
            }
        });
    }

    private void render() {
        content.removeAllViews();
        JSONArray selected = draft.optJSONArray("selected");
        JSONArray sources = draft.optJSONArray("sources");
        JSONArray targets = draft.optJSONArray("targets");
        dialog.setPositiveEnabled(selected != null);
        if (selected == null || sources == null || targets == null) {
            content.addView(text(tr("保存失败，请重试")));
            return;
        }
        if (mac) picker(tr("映射方案"), "preset", -1, draft.optInt("preset"),
                tr("原始按键"), tr("快捷键习惯"), tr("物理位置"), tr("自定义"));
        for (int row = 0; row < 3; row++) {
            int current = selected.optInt(row);
            String[] options = new String[current == 3 ? 4 : 3];
            for (int i = 0; i < 3; i++) options[i] = targets.optString(i);
            if (current == 3) options[3] = tr("自定义");
            picker(sources.optString(row), "key", row, current, options);
        }
        ui.gap(content, 8);
        TextView note = ui.text(device && !reset ? tr("仅此设备") : tr("部分快捷键可能只在本机生效，远端不会响应。"), 12, false);
        note.setTextColor(SessionControls.GLASS_TEXT_SECONDARY);
        content.addView(note);
    }
}
