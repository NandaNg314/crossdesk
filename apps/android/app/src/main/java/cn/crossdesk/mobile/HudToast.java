package cn.crossdesk.mobile;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.WeakHashMap;

/** 顶部居中毛玻璃胶囊轻提示（Apple HIG / Linear HUD Toast），无可用 Activity 时回退原生 Toast。 */
final class HudToast {
    private static final long SHOW_DURATION_MS = 2000L;
    private static final long ANIM_DURATION_MS = 180L;
    private static final WeakHashMap<ViewGroup, ActiveToast> ACTIVE = new WeakHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final class ActiveToast {
        final View view;
        final Runnable dismiss;

        ActiveToast(View view, Runnable dismiss) {
            this.view = view;
            this.dismiss = dismiss;
        }
    }

    private HudToast() {}

    static void show(Activity activity, CharSequence text) {
        if (text == null || text.length() == 0) return;
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            if (activity != null) fallback(activity, text);
            return;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(() -> show(activity, text));
            return;
        }
        Window window = activity.getWindow();
        View decor = window == null ? null : window.getDecorView();
        if (!(decor instanceof FrameLayout)) {
            fallback(activity, text);
            return;
        }
        showOnDecor(activity, (FrameLayout) decor, text);
    }

    static void show(Context context, CharSequence text) {
        if (text == null || text.length() == 0 || context == null) return;
        Activity activity = unwrapActivity(context);
        if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
            show(activity, text);
            return;
        }
        fallback(context, text);
    }

    private static Activity unwrapActivity(Context context) {
        Context current = context;
        for (int depth = 0; depth < 8 && current != null; depth++) {
            if (current instanceof Activity) return (Activity) current;
            if (current instanceof ContextWrapper) {
                Context base = ((ContextWrapper) current).getBaseContext();
                if (base == current) break;
                current = base;
            } else {
                break;
            }
        }
        return null;
    }

    private static void fallback(Context context, CharSequence text) {
        Context appContext = context.getApplicationContext();
        Context target = appContext != null ? appContext : context;
        Runnable run = () -> Toast.makeText(target, text, Toast.LENGTH_SHORT).show();
        if (Looper.myLooper() == Looper.getMainLooper()) run.run();
        else MAIN.post(run);
    }

    private static void showOnDecor(Activity activity, FrameLayout decor, CharSequence text) {
        ActiveToast previous = ACTIVE.remove(decor);
        if (previous != null) {
            MAIN.removeCallbacks(previous.dismiss);
            previous.view.animate().cancel();
            decor.removeView(previous.view);
        }

        TypedValue themeAttr = new TypedValue();
        boolean dark = activity.getTheme().resolveAttribute(R.attr.appDarkTheme, themeAttr, true)
                && themeAttr.data != 0;
        float density = activity.getResources().getDisplayMetrics().density;
        int dp12 = Math.round(12 * density);
        int dp16 = Math.round(16 * density);
        int dp9 = Math.round(9 * density);
        int hairline = Math.max(1, Math.round(0.75f * density));

        TextView pill = new TextView(activity);
        pill.setText(text);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        pill.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        pill.setFontFeatureSettings("tnum");
        pill.setTextColor(dark ? 0xFFEDEDEF : 0xFF1D1D1F);
        pill.setGravity(Gravity.CENTER);
        pill.setMaxLines(3);
        pill.setEllipsize(TextUtils.TruncateAt.END);
        pill.setIncludeFontPadding(false);
        pill.setPadding(dp16, dp9, dp16, dp9);
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        pill.setMaxWidth(Math.min(Math.round(360 * density), Math.max(Math.round(180 * density), screenWidth - Math.round(48 * density))));
        pill.setClickable(false);
        pill.setFocusable(false);
        pill.setElevation(Math.round(8 * density));
        pill.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        GradientDrawable bg = new GradientDrawable();
        // 深色 #121215 约 92% 不透明，浅色纯白约 92% + 细描边
        bg.setColor(dark ? 0xEB121215 : 0xEBFFFFFF);
        bg.setCornerRadius(999 * density);
        bg.setStroke(hairline, dark ? 0x1FFFFFFF : 0x14000000);
        pill.setBackground(bg);

        int topInset = resolveTopInset(decor, density);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        params.topMargin = topInset + dp12;
        params.leftMargin = dp16;
        params.rightMargin = dp16;

        decor.addView(pill, params);

        PathInterpolator ease = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
        Runnable dismiss = () -> {
            ActiveToast current = ACTIVE.get(decor);
            if (current == null || current.view != pill) return;
            ACTIVE.remove(decor);
            if (ValueAnimator.areAnimatorsEnabled() && pill.isAttachedToWindow()) {
                pill.animate().alpha(0f).translationY(-Math.round(8 * density))
                        .setDuration(ANIM_DURATION_MS).setInterpolator(ease)
                        .withEndAction(() -> decor.removeView(pill)).start();
            } else {
                decor.removeView(pill);
            }
        };

        ActiveToast entry = new ActiveToast(pill, dismiss);
        ACTIVE.put(decor, entry);
        pill.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                MAIN.removeCallbacks(dismiss);
                v.animate().cancel();
                ActiveToast current = ACTIVE.get(decor);
                if (current == entry) ACTIVE.remove(decor);
            }
        });

        if (ValueAnimator.areAnimatorsEnabled()) {
            pill.setAlpha(0f);
            pill.setTranslationY(-Math.round(10 * density));
            pill.animate().alpha(1f).translationY(0f)
                    .setDuration(ANIM_DURATION_MS).setInterpolator(ease).start();
        }
        MAIN.postDelayed(dismiss, SHOW_DURATION_MS);
    }

    @SuppressWarnings("deprecation")
    private static int resolveTopInset(View decor, float density) {
        WindowInsets insets = decor.getRootWindowInsets();
        if (insets == null) return Math.round(28 * density);
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout());
            return bars.top;
        }
        return insets.getSystemWindowInsetTop();
    }
}
