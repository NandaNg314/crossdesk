package cn.crossdesk.mobile;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;

/**
 * Applies the session orientation policy. Supports manual in-session switching
 * across Landscape / Portrait / Auto on both phones and tablets.
 */
final class RemoteOrientation {
    static final String AUTO_ROTATE = "autoRotate";
    private static final String LOCKED_LANDSCAPE = "lockedLandscape";
    static final int MODE_AUTO = 0;
    static final int MODE_LANDSCAPE = 1;
    static final int MODE_PORTRAIT = 2;

    private final Activity activity;
    private boolean autoLandscape;
    private int mode = MODE_AUTO;

    RemoteOrientation(Activity activity) { this.activity = activity; }

    static boolean enabled(SharedPreferences profile, SharedPreferences global) {
        // Older versions only stored a global landscape lock, including for device profiles.
        return profile.getBoolean(AUTO_ROTATE, !global.getBoolean("autoLandscape", false));
    }

    void begin(boolean autoLandscape, boolean fullScreenPhone) {
        this.autoLandscape = autoLandscape;
        this.mode = (autoLandscape && fullScreenPhone) ? MODE_LANDSCAPE : MODE_AUTO;
        apply();
    }

    void beginWithMode(int savedMode, boolean autoLandscape) {
        this.autoLandscape = autoLandscape;
        this.mode = (savedMode >= MODE_AUTO && savedMode <= MODE_PORTRAIT) ? savedMode : MODE_AUTO;
        apply();
    }

    boolean autoLandscape() { return autoLandscape; }

    int mode() { return mode; }

    int cycleMode() {
        mode = switch (mode) {
            case MODE_LANDSCAPE -> MODE_PORTRAIT;
            case MODE_PORTRAIT -> MODE_AUTO;
            default -> MODE_LANDSCAPE;
        };
        apply();
        return mode;
    }

    void setMode(int nextMode) {
        mode = (nextMode >= MODE_AUTO && nextMode <= MODE_PORTRAIT) ? nextMode : MODE_AUTO;
        apply();
    }

    String modeLabel() {
        return switch (mode) {
            case MODE_LANDSCAPE -> L10n.tr("横屏");
            case MODE_PORTRAIT -> L10n.tr("竖屏");
            default -> L10n.tr("自动");
        };
    }

    void end() {
        autoLandscape = false;
        mode = MODE_AUTO;
    }

    void update(boolean fullScreenPhone) {
        apply();
    }

    @SuppressLint("SourceLockedOrientationActivity")
    private void apply() {
        int orientation = switch (mode) {
            case MODE_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
            case MODE_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
            default -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR;
        };
        if (activity.getRequestedOrientation() != orientation) {
            activity.setRequestedOrientation(orientation);
        }
    }

    private static boolean lockedLandscape(SharedPreferences profile, SharedPreferences global) {
        // A saved autoRotate=false had no direction. Only the older explicit landscape option implies landscape.
        return profile.getBoolean(LOCKED_LANDSCAPE,
                !profile.contains(AUTO_ROTATE) && global.getBoolean("autoLandscape", false));
    }

    static void copyDefaults(SharedPreferences global, SharedPreferences.Editor profile) {
        profile.putBoolean(AUTO_ROTATE, enabled(global, global))
                .putBoolean(LOCKED_LANDSCAPE, lockedLandscape(global, global));
    }

    private static boolean isLandscape(Activity activity) {
        return activity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    static void setEnabled(Activity activity, SharedPreferences profile, boolean enabled) {
        SharedPreferences.Editor edit = profile.edit().putBoolean(AUTO_ROTATE, enabled);
        if (!enabled) edit.putBoolean(LOCKED_LANDSCAPE, isLandscape(activity));
        edit.apply();
    }

    @SuppressLint("SourceLockedOrientationActivity")
    static void apply(Activity activity, SharedPreferences profile, SharedPreferences global, boolean fullScreenPhone) {
        int orientation;
        if (!fullScreenPhone) {
            orientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER;
        } else if (enabled(profile, global)) {
            // Rotate this session independently of the phone's rotation lock.
            orientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR;
        } else {
            boolean landscape = lockedLandscape(profile, global);
            if (landscape == isLandscape(activity)) {
                // Keep the current side, including reverse landscape.
                orientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED;
            } else {
                // Restore the saved direction after reconnecting or leaving multi-window mode.
                orientation = landscape ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
            }
        }
        if (activity.getRequestedOrientation() != orientation) activity.setRequestedOrientation(orientation);
    }

    @SuppressLint("SourceLockedOrientationActivity")
    static void apply(Activity activity, boolean autoRotate, boolean fullScreenPhone) {
        int orientation;
        if (!fullScreenPhone) {
            orientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER;
        } else if (autoRotate) {
            orientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR;
        } else if (activity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE) {
            orientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED;
        } else {
            orientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
        }
        if (activity.getRequestedOrientation() != orientation) activity.setRequestedOrientation(orientation);
    }
}
