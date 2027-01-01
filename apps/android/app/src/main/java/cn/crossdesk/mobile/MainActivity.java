package cn.crossdesk.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.UiModeManager;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.hardware.input.InputManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.*;
import android.text.method.PasswordTransformationMethod;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import cn.crossdesk.mobile.VirtualMousePreference.Mode;

import static cn.crossdesk.mobile.MobileUi.DANGER_FILL;

public final class MainActivity extends Activity implements NativeSession.Listener {
    private MobileUi ui;
    private PageHost pageHost;
    private AboutPages aboutPages;
    private AppUpdateChecker appUpdates;
    private AppUpdateInstaller appUpdateInstaller;
    private View settingsUpdateDot, aboutUpdateDot, settingsUpdateButton, aboutUpdateRow;
    private TextView aboutUpdateLabel;
    private boolean navigatingBack;
    private FrameLayout canvas, safeArea;
    private View buttonBar;
    // A per-app night override can mask system changes from onConfigurationChanged.
    private final BroadcastReceiver systemAppearance=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) { applySystemBars(); }
    };
    private LinearLayout root;
    private EditText remote;
    private boolean connectViewOnly;
    private TextView status, signalBadge, identitySummary;
    private AnnouncementInbox announcementInbox;
    private AnnouncementView announcementView;
    private TextView announcementBadge;
    private View announcementRefresh;
    private String announcementServer="";
    private static final String FIXED_PICTURE = "fixedPicture";
    private static final String AUTO_CAPTURE_MOUSE = "autoCaptureMouse";
    private static final String EDGE_VIDEO = "edgeVideo";
    private static final String MUTED = "remoteAudioMuted";
    private static final String CLIPBOARD_SYNC = "clipboardSync";
    private static final String AUTO_PICTURE_IN_PICTURE = "autoPictureInPicture";
    private static final String RIGHT_CTRL_AS_WIN = "rightCtrlAsWin", ALT_CAPS_AS_ALT_TAB = "altCapsAsAltTab",
            MOUSE_BACK_AS_RIGHT_CLICK = "mouseBackAsRightClick";
    private SharedPreferences preferences;
    private ThemeMode.Choice themeMode;
    private String settingsDeviceId;
    private boolean recreatingForTheme, skipThemeConsent;
    private RecentConnections history;
    private final RecentConnectionPresence recentPresence=new RecentConnectionPresence();
    private LinearLayout recentGrid;
    private TextView recentCount, recentFilterButton;
    private String recentFilter, recentFilterServer;
    private int recentColumns=2;
    private final Runnable presenceTick=new Runnable(){public void run(){
        if(!recentPresence.isConnected())return;
        recentPresence.maintain(android.os.SystemClock.elapsedRealtime());
        mainHandler.postDelayed(this,1000);
    }};
    private RemotePreviewStore previews;
    private RemotePreviewStore.Capture previewCapture;
    private boolean previewCopying,updatingPreviewSwitch;
    private int previewAttempts;
    private Switch previewSwitch;
    private TextView clearPreviewsButton,previewCleanupError;
    private AlertDialog previewDialog;
    private MobileUi.GlassDialog clipboardDialog;
    private final java.util.List<Runnable> previewCards=new java.util.ArrayList<>();
    private final Runnable previewChanged=this::renderPreviews;
    private NativeSession session, signaling;
    private final android.net.ConnectivityManager.NetworkCallback signalingNetwork =
        new android.net.ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(android.net.Network network) {
                runOnUiThread(() -> verifySignaling());
            }
        };
    private void verifySignaling() {
        if ((signaling == null && session == null) || !hasNetworkConsent()) return;
        boolean canResume = foreground && resumed && !isInPictureInPictureMode() &&
                getSystemService(android.net.ConnectivityManager.class).getActiveNetwork() != null;
        if (signaling != null) signaling.verifySignaling(canResume);
        if (session != null && session != signaling) session.verifySignaling(canResume);
    }
    private void markSignalingBackgrounded() {
        if (signaling != null) signaling.markBackgrounded();
        if (session != null && session != signaling) session.markBackgrounded();
    }
    private String signalingServer="", localIdentity="", signalError="";
    private int signalState=-1;
    private boolean foreground, resumed;
    private boolean keyboardCaptureRequested;
    private boolean mouseBackAsRightClick;
    private boolean pictureInPictureUi;
    private boolean enteredPictureInPicture;
    private BackgroundSession backgroundSession;
    private int videoWidth,videoHeight;
    private final RemotePictureInPicture pictureInPicture=new RemotePictureInPicture();
    private RemoteVideoView video;
    private FloatingKeymapStore keymapStore;
    private FloatingKeymapOverlay keymapOverlay;
    private RemoteOrientation remoteOrientation;
    private SessionControls controls;
    private Dialog passwordDialog, progressDialog, privacyDialog;
    private MobileUi.GlassDialog disconnectDialog;
    private TextView disconnectMessage, lockAction, disconnectAction, cancelDisconnect;
    private AlertDialog connectionDialog;
    private String pendingConnectionMessage="";
    private MobileUi.GlassDialog remoteUpdateDialog;
    private MobileUi.GlassDialog privacyUnlockDialog, windowsUnlockDialog;
    private RemoteVersionCheck remoteVersionCheck;
    private LanDeviceDiscovery lanDiscovery;
    private LinearLayout lanSection;
    private boolean lanPreferredActive;
    private boolean lanFallbackUsed;
    private String lanOriginId = "";
    private String lanFallbackId = "";
    private String lanFallbackSecret = "";
    private boolean lanFallbackSaved;
    private boolean lanFallbackViewOnly;
    private boolean lanFallbackRemember;
    private String host, connectedRemote="", hostPlatform="", remoteClipboard="", pendingPassword="", page="home";
    private final Runnable lanRecentRefreshRunnable = () -> {
        if (foreground && "home".equals(page) && session == null) {
            renderRecentConnections();
            renderSignaling();
        }
    };
    private int port,selectedDisplay;
    private JSONArray displays=new JSONArray();
    private boolean ready,rememberPassword;
    private boolean remoteServiceAvailable;
    private NativeSession documentSession;
    private java.io.File documentToSave;
    // 每次选择使用独立请求号，防止旧会话的迟到结果覆盖当前正在选择的文件。
    private int documentRequest,nextDocumentRequest=1000;
    private final Runnable documentTimeout=()->{if(documentSession!=null&&!foreground)end(L10n.tr("文件选择已超时，会话已结束"));};
    private RemoteVideoSettings videoSettings=new RemoteVideoSettings(1);
    private SharedPreferences sessionDefaults;
    private final android.os.Handler mainHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable videoSettingsTimeout;
    private RemoteDisplayResolutions displayResolutions=new RemoteDisplayResolutions();
    private Runnable displayResolutionTimeout;
    private String keyboardProfile = "";
    private final java.util.Set<Integer> mappedShortcuts = new java.util.HashSet<>();
    private final java.util.Set<Integer> mappedKeys = new java.util.HashSet<>();
    private int nextKeymapVaultReqId = 1000;
    private int pendingKeymapUploadReqId = -1;
    private int pendingKeymapFetchReqId = -1;
    private long localKeymapRevision = 0;
    private long fetchKeymapBaseRevision = 0;
    private Runnable keymapUploadTimeout;
    private Runnable keymapFetchTimeout;
    // data 与整帧的 UTF-8 预算，和 JNI 侧 60000 字节上限保持余量。
    private static final int KEYMAP_DATA_LIMIT_BYTES = 56000;
    private static final int KEYMAP_FRAME_LIMIT_BYTES = 60000;

    private String mappingKey(boolean device) {
        return "keyboardMapping/" + hostPlatform + (device ? "/" + serverKey() + "/" + connectedRemote : "");
    }

    private String keymapKeyboardField() {
        return "macos".equals(hostPlatform) ? "keyboard_macos" : "keyboard_windows";
    }

    private String keymapKeyboardGlobalKey() {
        return "macos".equals(hostPlatform) ? "keyboardMapping/macos" : "keyboardMapping/windows";
    }

    private String effectiveKeymapKeyboardProfile() {
        String profile = preferences.getString(mappingKey(true), null);
        return profile != null ? profile : preferences.getString(keymapKeyboardGlobalKey(), "");
    }

    private int nextKeymapVaultRequestId() {
        nextKeymapVaultReqId = nextKeymapVaultReqId == 0x7FFFFFFF ? 1001 : nextKeymapVaultReqId + 1;
        return nextKeymapVaultReqId;
    }

    private void clearKeymapVaultRequests() {
        pendingKeymapUploadReqId = -1;
        pendingKeymapFetchReqId = -1;
        if (keymapUploadTimeout != null) mainHandler.removeCallbacks(keymapUploadTimeout);
        if (keymapFetchTimeout != null) mainHandler.removeCallbacks(keymapFetchTimeout);
        keymapUploadTimeout = null;
        keymapFetchTimeout = null;
    }

    private void loadKeyboardMapping() {
        String profile = preferences.getString(mappingKey(true), preferences.getString(mappingKey(false), ""));
        if (profile.equals(keyboardProfile)) return;
        releaseKeys();
        keyboardProfile = profile;
        mappedKeys.clear();
        mappedShortcuts.clear();
        if (profile.isEmpty()) return;
        JSONObject model = KeyboardMappingDialog.model(profile, false, false, "", -1, -1);
        JSONArray keys = model.optJSONArray("typing"), shortcuts = model.optJSONArray("shortcuts");
        if (keys == null || shortcuts == null) {
            android.util.Log.w("CrossDesk", "Ignoring unreadable keyboard mapping profile");
            keyboardProfile = "";
            mappedKeys.clear();
            mappedShortcuts.clear();
            return;
        }
        for (int n=0; n<keys.length(); ++n) mappedKeys.add(keys.optInt(n));
        for (int n=0; n<shortcuts.length(); ++n) mappedShortcuts.add(shortcuts.optInt(n));
    }

    private boolean mappingEnabled() {
        return !keyboardProfile.isEmpty() && controls != null && !controls.gameModeActive();
    }

    private final RemotePhysicalKeyboard physicalKeyboard = new RemotePhysicalKeyboard((code, down) -> {
        if (session != null) session.key(code, down, mappingEnabled() ? keyboardProfile : "",
                controls != null && controls.swapMacCtrlCmd());
    }, this::sendText);
    private final InputManager.InputDeviceListener inputDevices = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) {}
        @Override public void onInputDeviceChanged(int id) { physicalKeyboard.releaseDevice(id); }
        @Override public void onInputDeviceRemoved(int id) {
            physicalKeyboard.releaseDevice(id);
            if (video != null) video.inputDeviceRemoved(id);
        }
    };
    private Runnable backAction;

    @Override public void onCreate(Bundle state){
        preferences=getSharedPreferences("settings",MODE_PRIVATE);
        themeMode=ThemeMode.read(preferences);
        ThemeMode.applyToSystem(this,themeMode);
        setTheme(themeMode.isDark(getResources().getConfiguration())?R.style.AppThemeDark:R.style.AppThemeLight);
        super.onCreate(state);
        // Configure edge-to-edge before installing the decor, including on recreation.
        if (Build.VERSION.SDK_INT>=35) getWindow().setDecorFitsSystemWindows(false);
        connectViewOnly = state != null && state.getBoolean("connectViewOnly");
        getSystemService(InputManager.class).registerInputDeviceListener(inputDevices, null);
        getSystemService(android.net.ConnectivityManager.class).registerDefaultNetworkCallback(signalingNetwork);
        ui=new MobileUi(this);history=new RecentConnections(this);keymapStore=new FloatingKeymapStore(this);remoteOrientation=new RemoteOrientation(this);
        lanDiscovery=new LanDeviceDiscovery(this,this::onLanDiscoveryChanged);
        pageHost=new PageHost(ui);setContentView(pageHost);
        if (Build.VERSION.SDK_INT>=35) {
            // The decor reads the theme's contrast policy during setContentView.
            getWindow().setNavigationBarContrastEnforced(false);
            registerReceiver(systemAppearance,new IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED),RECEIVER_NOT_EXPORTED);
        }
        // Session menus, editors and view-only mode can change within the
        // same window. Observe the activity tree once across reconnections.
        if (Build.VERSION.SDK_INT >= 36 && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
            pageHost.getViewTreeObserver().addOnGlobalLayoutListener(this::syncKeyboardCapture);
            pageHost.getViewTreeObserver().addOnGlobalFocusChangeListener((old, next) -> syncKeyboardCapture());
        }
        host=preferences.getString("host","api.crossdesk.cn");port=preferences.getInt("port",9099);
        physicalKeyboard.setRightCtrlAsWin(preferences.getBoolean(RIGHT_CTRL_AS_WIN, false));
        physicalKeyboard.setAltCapsAsAltTab(preferences.getBoolean(ALT_CAPS_AS_ALT_TAB, false));
        mouseBackAsRightClick = preferences.getBoolean(MOUSE_BACK_AS_RIGHT_CLICK, false);
        recentPresence.sender=ids->{if(signaling!=null&&!signaling.isClosed())signaling.presenceRequest(ids);};
        recentPresence.changed=this::renderRecentConnections;
        sessionDefaults = preferences;
        remoteVersionCheck=new RemoteVersionCheck(this::showRemoteUpdate);
        appUpdates=new AppUpdateChecker(applicationVersion(),this::renderAppUpdates);
        appUpdateInstaller=new AppUpdateInstaller(this,this::renderAppUpdates);
        previews=RemotePreviewStore.get(this);previews.addListener(previewChanged);previews.enforceConsent();
        if (getLastNonConfigurationInstance() instanceof AnnouncementInbox inbox
                && state != null && serverKey().equals(state.getString("themeServer"))) {
            announcementInbox=inbox;
            announcementServer=serverKey();
        } else {
            announcementInbox=new AnnouncementInbox(new java.io.File(getNoBackupFilesDir(),"AnnouncementReads"));
        }
        announcementInbox.sender=(request,id)->{if(signaling!=null&&!signaling.isClosed())signaling.announcementRequest(request,id);else announcementInbox.failed(id);};
        announcementInbox.changed=this::renderAnnouncements;
        restoreThemePage(state);
    }
    // Keep the in-memory catalog across a theme change, including paged and offline items.
    // close() detaches the old activity's callbacks before the new one binds them.
    @Override public Object onRetainNonConfigurationInstance() {
        return recreatingForTheme ? announcementInbox : null;
    }
    private void restoreThemePage(Bundle state) {
        if (state == null || !state.containsKey("themePage")) { home(""); return; }
        skipThemeConsent=state.getBoolean("skipThemeConsent");
        updateHomeOrientation();
        recentFilter=state.getString("themeRecentFilter");
        recentFilterServer=state.getString("themeServer");
        String savedPage=state.getString("themePage", "home");
        switch (savedPage) {
            case "settings" -> settings(state.getBoolean("serverExpanded"));
            case "device-settings" -> {
                JSONObject device=serverKey().equals(state.getString("themeServer"))
                        ? history.find(serverKey(),state.getString("themeDevice","")) : null;
                if (device!=null) deviceSettings(device);
                else home("");
            }
            case "privacy" -> privacyPage();
            case "privacy-policy" -> privacyPolicyPage();
            case "announcements" -> announcements();
            case "announcement-detail" -> {
                AnnouncementInbox.Item item=announcementInbox.find(state.getLong("themeAnnouncement"),
                        state.getLong("themeRevision"));
                if (item!=null) announcementDetail(item);
                else announcements();
            }
            case "home", "session" -> {
                home(state.getString("themeConnectionMessage", ""));
                if (state.containsKey("themeRemoteInput")) remote.setText(state.getString("themeRemoteInput"));
            }
            default -> aboutPages().restore(savedPage);
        }
    }
    private boolean themeChanged() {
        return themeMode.isDark(getResources().getConfiguration())!=ui.dark;
    }
    private void recreateForTheme() {
        if (recreatingForTheme || isFinishing()) return;
        recreatingForTheme=true;
        pageHost.finish();
        skipThemeConsent=foreground&&(privacyDialog==null||!privacyDialog.isShowing());
        recreate();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("connectViewOnly", connectViewOnly);
        if (!recreatingForTheme) return;
        state.putString("themePage",page);
        state.putString("themeServer",serverKey());
        state.putString("themeRecentFilter",recentFilter);
        if ("device-settings".equals(page)) state.putString("themeDevice",settingsDeviceId);
        if ("settings".equals(page) && root != null) {
            View serverFields = root.findViewById(R.id.server_fields);
            state.putBoolean("serverExpanded", serverFields != null && serverFields.getVisibility() == View.VISIBLE);
        }
        if ("announcement-detail".equals(page) && announcementView != null) {
            state.putLong("themeAnnouncement",announcementView.id);
            state.putLong("themeRevision",announcementView.revision);
        }
        state.putBoolean("skipThemeConsent",skipThemeConsent);
        state.putString("themeConnectionMessage",pendingConnectionMessage);
        if ("home".equals(page) && remote!=null) state.putString("themeRemoteInput",remote.getText().toString());
    }
    private int dp(float value){return ui.dp(value);}
    private LinearLayout column(){return ui.column();}
    private LinearLayout row(){return ui.row();}
    private TextView text(String title,int size,boolean bold){return ui.text(title,size,bold);}
    private String serverKey(){return host+":"+port;}
    private void toast(String value){HudToast.show(this,value);}
    private void hideKeyboard(){((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);root.clearFocus();}
    // Legacy inset handling also includes the IME on non-session pages. The
    // per-page decor-fitting call below is restricted to Android 11–14.
    @SuppressWarnings("deprecation")
    private void installRoot(String nextPage,boolean sessionPage){
        PageHost.Motion motion=PageHost.Motion.NONE;
        if(canvas!=null&&foreground&&!page.equals(nextPage)){
            if(nextPage.equals("session"))motion=PageHost.Motion.SESSION_IN;
            else if(page.equals("session"))motion=PageHost.Motion.SESSION_OUT;
            else motion=navigatingBack||nextPage.equals("home")?PageHost.Motion.POP:PageHost.Motion.PUSH;
        }
        if(root!=null)hideKeyboard();
        boolean leavingAbout = page.equals("about") && !nextPage.equals("about");
        page=nextPage;
        if(leavingAbout)appUpdateInstaller.stop();
        syncKeyboardCapture();
        // Remote controls own the IME inset. Android 11–14 otherwise also resize
        // the content, unlike Android 15's enforced edge-to-edge layout.
        if(Build.VERSION.SDK_INT>=30&&Build.VERSION.SDK_INT<35)getWindow().setDecorFitsSystemWindows(!sessionPage);
        boolean edge = sessionPage && Build.VERSION.SDK_INT >= 30 && preferences.getBoolean(EDGE_VIDEO, false);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowManager.LayoutParams params = getWindow().getAttributes();
            int mode = edge ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                            : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
            if (params.layoutInDisplayCutoutMode != mode) {
                params.layoutInDisplayCutoutMode = mode;
                getWindow().setAttributes(params);
            }
        }
        signalBadge=null;identitySummary=null;announcementBadge=null;announcementView=null;announcementRefresh=null;
        settingsUpdateDot=null;aboutUpdateDot=null;settingsUpdateButton=null;aboutUpdateRow=null;aboutUpdateLabel=null;
        previewSwitch=null;clearPreviewsButton=null;previewCleanupError=null;previewCards.clear();recentGrid=null;
        canvas=new FrameLayout(this);canvas.setBackgroundColor(sessionPage?Color.BLACK:ui.background);
        canvas.setClipChildren(false);canvas.setClipToPadding(false);
        safeArea=new FrameLayout(this);safeArea.setMotionEventSplittingEnabled(true);
        safeArea.setClipChildren(false);safeArea.setClipToPadding(false);
        canvas.addView(safeArea,new FrameLayout.LayoutParams(-1,-1));
        root=ui.pageColumn(sessionPage?0:nextPage.equals("home")?1200:720);root.setMotionEventSplittingEnabled(true);
        root.setClipChildren(false);root.setClipToPadding(false);
        safeArea.addView(root,new FrameLayout.LayoutParams(-1,-1,Gravity.TOP|Gravity.CENTER_HORIZONTAL));
        buttonBar=null;
        if (Build.VERSION.SDK_INT>=35 && !sessionPage) {
            buttonBar=new View(this);
            canvas.addView(buttonBar,new FrameLayout.LayoutParams(0,0));
        }
        safeArea.setOnApplyWindowInsetsListener((view,insets)->{
            if (view==safeArea) layoutButtonBar(insets);
            if(sessionPage&&(pictureInPictureUi||isInPictureInPictureMode())){view.setPadding(0,0,0,0);return insets;}
            if(sessionPage&&Build.VERSION.SDK_INT>=30){
                int bars=WindowInsets.Type.systemBars();
                android.graphics.Insets safe=insets.getInsets(bars|WindowInsets.Type.displayCutout());
                boolean extend=edge&&!isInMultiWindowMode();
                android.graphics.Insets pad=extend?insets.getInsets(bars):safe;
                view.setPadding(pad.left,pad.top,pad.right,pad.bottom);
                if(controls!=null){
                    if(view==safeArea&&edge)controls.setCutouts(extend?insets.getDisplayCutout():null,safe,pad);
                    controls.setSafeHorizontalInsets(pad.left,pad.right);
                    controls.syncKeymapEditorInsets();
                    controls.keyboardInsets(Math.max(0,insets.getInsets(WindowInsets.Type.ime()).bottom-pad.bottom),insets.isVisible(WindowInsets.Type.ime()),pad.bottom);
                }
            }else if(Build.VERSION.SDK_INT>=30){
                android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                android.graphics.Insets gestures=insets.getInsets(WindowInsets.Type.mandatorySystemGestures());
                android.graphics.Insets ime=insets.getInsets(WindowInsets.Type.ime());
                int bottom=Math.max(Math.max(bars.bottom,gestures.bottom),ime.bottom);
                view.setPadding(bars.left,bars.top,bars.right,bottom);
                if(controls!=null){
                    controls.setSafeHorizontalInsets(bars.left,bars.right);
                    controls.syncKeymapEditorInsets();
                }
            }else{
                int l=insets.getSystemWindowInsetLeft(), r=insets.getSystemWindowInsetRight();
                view.setPadding(l,insets.getSystemWindowInsetTop(),r,insets.getSystemWindowInsetBottom());
                if(controls!=null){
                    controls.setSafeHorizontalInsets(l,r);
                    controls.syncKeymapEditorInsets();
                }
            }
            return insets;
        });
        if(sessionPage)observeSessionImeAnimation(safeArea);
        if(!sessionPage)root.setFocusableInTouchMode(true);
        pageHost.show(canvas,motion);
        applySystemBars();
    }
    // Some Android 15 taskbars tint the three buttons with the system palette even
    // when the app requests another appearance. Leave gesture insets transparent.
    private void layoutButtonBar(WindowInsets insets) {
        if (Build.VERSION.SDK_INT<35 || buttonBar==null) return;
        android.graphics.Insets buttons=android.graphics.Insets.min(
                insets.getInsets(WindowInsets.Type.navigationBars()),
                insets.getInsets(WindowInsets.Type.tappableElement()));
        int side=Math.max(buttons.left,buttons.right);
        int width=side>0?side:FrameLayout.LayoutParams.MATCH_PARENT;
        int height=side>0?FrameLayout.LayoutParams.MATCH_PARENT:buttons.bottom;
        int gravity=side==0?Gravity.BOTTOM:buttons.left>0?Gravity.LEFT:Gravity.RIGHT;
        FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)buttonBar.getLayoutParams();
        if (params.width==width && params.height==height && params.gravity==gravity) return;
        buttonBar.setLayoutParams(new FrameLayout.LayoutParams(width,height,gravity));
        applySystemBars();
    }

    private void applySessionRefreshRate(boolean highRefresh) {
        Window window = getWindow();
        if (window == null) return;
        float targetRate = 0f;
        if (highRefresh) {
            Display display = Build.VERSION.SDK_INT >= 30
                    ? getDisplay()
                    : getWindowManager().getDefaultDisplay();
            if (display != null) {
                Display.Mode current = display.getMode();
                float maxRate = current != null ? current.getRefreshRate() : 0f;
                for (Display.Mode mode : display.getSupportedModes()) {
                    if (current != null
                            && (mode.getPhysicalWidth() != current.getPhysicalWidth()
                            || mode.getPhysicalHeight() != current.getPhysicalHeight())) {
                        continue;
                    }
                    if (mode.getRefreshRate() > maxRate) maxRate = mode.getRefreshRate();
                }
                if (maxRate >= 60f) targetRate = maxRate;
            }
        }
        WindowManager.LayoutParams attrs = window.getAttributes();
        if (Math.abs(attrs.preferredRefreshRate - targetRate) > 0.1f) {
            attrs.preferredRefreshRate = targetRate;
            window.setAttributes(attrs);
        }
    }

    private void updateSessionKeyboardInsets(View view,WindowInsets insets,int navigationBottom){
        if(android.os.Build.VERSION.SDK_INT<30||view!=safeArea||controls==null||pictureInPictureUi||isInPictureInPictureMode())return;
        int ime=WindowInsets.Type.ime();
        controls.keyboardInsets(Math.max(0,insets.getInsets(ime).bottom-navigationBottom),insets.isVisible(ime),navigationBottom);
    }
    private void observeSessionImeAnimation(View view){
        if(android.os.Build.VERSION.SDK_INT<30)return;
        view.setWindowInsetsAnimationCallback(new WindowInsetsAnimation.Callback(WindowInsetsAnimation.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE){
            @Override public WindowInsets onProgress(WindowInsets insets,List<WindowInsetsAnimation> running){return insets;}
            @Override public void onEnd(WindowInsetsAnimation animation){
                if((animation.getTypeMask()&WindowInsets.Type.ime())==0||view!=safeArea||
                        controls==null||pictureInPictureUi||isInPictureInPictureMode())return;
                // Let the normal insets dispatch deliver the final IME state; reading cached
                // root insets here can feed stale visible=false values and dismiss controls.
                view.requestApplyInsets();
            }
        });
    }
    // Android 8–10 require system UI flags instead of WindowInsetsController.
    @SuppressWarnings("deprecation")
    private void applySystemBars() {
        boolean sessionPage = "session".equals(page);
        applySessionRefreshRate(sessionPage && !pictureInPictureUi && !isInPictureInPictureMode());
        boolean immersive = sessionPage && !isInMultiWindowMode();
        boolean lightBars = !sessionPage && !ui.dark;
        if (Build.VERSION.SDK_INT < 35) {
            int color = sessionPage ? Color.BLACK : ui.background;
            getWindow().setStatusBarColor(color);
            getWindow().setNavigationBarColor(color);
        }
        if (video != null) {
            video.setImmersiveSession(immersive && !isInPictureInPictureMode());
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller == null) return;
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            boolean lightNavigation=lightBars;
            if (buttonBar!=null && buttonBar.getLayoutParams().height!=0) {
                lightNavigation=switch(getSystemService(UiModeManager.class).getNightMode()) {
                    case UiModeManager.MODE_NIGHT_YES -> false;
                    case UiModeManager.MODE_NIGHT_NO -> true;
                    default -> lightBars;
                };
                buttonBar.setBackgroundColor(getColor(lightNavigation?R.color.app_background_light:R.color.app_background_dark));
            }
            int appearance=(lightBars?WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS:0)
                    | (lightNavigation?WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS:0);
            controller.setSystemBarsAppearance(appearance,light);
            int bars = WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars();
            if (immersive) {
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(bars);
            } else {
                controller.show(bars);
            }
        } else {
            int flags = lightBars ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0;
            if (immersive) flags |= View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
    }
    private EditText field(String hint,int type){
        EditText v=new EditText(this);v.setHint(hint);v.setContentDescription(hint);v.setInputType(type);v.setSingleLine(true);v.setTextSize(16);v.setTextColor(ui.ink);v.setHintTextColor(ui.secondary);
        v.setPadding(dp(14),0,dp(14),0);v.setBackground(ui.fieldBackground());v.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);return v;
    }
    private LinearLayout navigation(String title,Runnable back){
        LinearLayout bar=row();bar.setPadding(dp(16),0,dp(16),0);root.addView(bar,ui.size(-1,56));
        bar.addView(ui.iconButton("back",L10n.tr("返回"),this::navigateBack),ui.size(44,44));
        TextView label=text(title,17,true);label.setGravity(Gravity.CENTER);label.setSingleLine();label.setEllipsize(TextUtils.TruncateAt.END);bar.addView(label,new LinearLayout.LayoutParams(0,-1,1));
        bar.addView(new View(this),ui.size(44,44));backAction=back;return bar;
    }
    LinearLayout formPage(String name,String title,Runnable back){
        installRoot(name,false);navigation(title,back);ScrollView scroll=new ScrollView(this);scroll.setId(R.id.page_scroll);scroll.setFillViewport(true);ui.hideScrollbars(scroll);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout content=column();content.setPadding(dp(16),dp(12),dp(16),dp(28));scroll.addView(content);return content;
    }
    LinearLayout section(LinearLayout content,String title){
        return section(content,title,MobileUi.SETTINGS_CARD_RADIUS);
    }
    private LinearLayout section(LinearLayout content,String title,int radius){
        return section(content,title,radius,null);
    }
    private LinearLayout section(LinearLayout content,String title,int radius,String help){
        if(!title.isEmpty()){
            TextView label=text(title,12,false);label.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));label.setTextColor(ui.secondary);label.setPadding(dp(16),dp(14),dp(16),dp(6));
            if(help!=null)label.setTooltipText(help);
            content.addView(label);
        }
        LinearLayout card=column();ui.card(card,radius);content.addView(card);return card;
    }
    void footer(LinearLayout content,String title){TextView v=text(title,12,false);v.setTextColor(ui.secondary);v.setLineSpacing(dp(3),1);v.setPadding(dp(16),dp(8),dp(16),dp(12));content.addView(v);}
    LinearLayout link(LinearLayout parent,String title,String detail,Runnable action){
        LinearLayout item=linkRow(parent,title,detail);
        item.setOnClickListener(v->action.run());
        return item;
    }
    private LinearLayout linkRow(LinearLayout parent,String title,String detail){
        LinearLayout item=row();item.setPadding(dp(16),dp(13),dp(14),dp(13));item.setMinimumHeight(dp(48));
        TextView titleView=text(title,16,false);titleView.setMaxLines(2);titleView.setEllipsize(TextUtils.TruncateAt.END);
        item.addView(titleView,new LinearLayout.LayoutParams(0,-2,1));
        TextView value=text(detail,14,false);value.setTextColor(ui.secondary);value.setSingleLine();value.setEllipsize(TextUtils.TruncateAt.END);value.setPaddingRelative(dp(8),0,dp(4),0);ui.tabular(value);item.addView(value);
        MobileUi.Icon chevron=ui.icon("chevron_right",ui.mutedIcon);
        LinearLayout.LayoutParams chevronLayout=ui.size(16,16);chevronLayout.setMarginStart(dp(4));
        item.addView(chevron,chevronLayout);
        item.setContentDescription(title+(detail.isEmpty()?"":"，"+detail));item.setClickable(true);item.setFocusable(true);
        MobileUi.applyPressFeedback(item);
        parent.addView(item);
        return item;
    }
    private boolean isTablet(){
        boolean tablet=getResources().getConfiguration().smallestScreenWidthDp>=600;
        if(android.os.Build.VERSION.SDK_INT>=30){
            android.graphics.Rect bounds=getWindowManager().getMaximumWindowMetrics().getBounds();
            tablet|=Math.min(bounds.width(),bounds.height())>=dp(600);
        }
        return tablet;
    }
    @android.annotation.SuppressLint("SourceLockedOrientationActivity") // Phones keep the portrait home; tablets and multi-window follow user rotation settings.
    private void updateHomeOrientation(){
        int orientation=isTablet()||isInMultiWindowMode()?ActivityInfo.SCREEN_ORIENTATION_FULL_USER:ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        if(getRequestedOrientation()!=orientation)setRequestedOrientation(orientation);
    }
    private void home(String message){
        backAction=null;updateHomeOrientation();installRoot("home",false);
        if(foreground&&hasNetworkConsent()&&lanDiscovery!=null&&session==null)lanDiscovery.start();
        LinearLayout toolbar=row();toolbar.setPadding(dp(16),0,dp(16),0);root.addView(toolbar,ui.size(-1,56));
        signalBadge=text("",12,true);signalBadge.setGravity(Gravity.CENTER_VERTICAL);signalBadge.setPadding(dp(12),0,dp(12),0);signalBadge.setSingleLine(true);signalBadge.setEllipsize(TextUtils.TruncateAt.END);
        signalBadge.setMaxWidth(dp(220));
        MobileUi.applyPressFeedback(signalBadge);
        signalBadge.setOnClickListener(v->{
            if(!preferences.getBoolean("networkConsent",false))consent(this::renderSignaling);
            else if(signalState==1)toast(L10n.tr("已连接 ")+serverKey());
            else {stopSignaling();ensureSignaling();}
        });renderSignaling();toolbar.addView(signalBadge,ui.size(-2,44));toolbar.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        FrameLayout announcementButton=(FrameLayout)ui.iconButton("envelope",L10n.tr("通知公告"),this::announcements);announcementButton.setClipChildren(false);toolbar.setClipChildren(false);toolbar.setClipToPadding(false);
        announcementBadge=text("",10,true);announcementBadge.setTextColor(Color.WHITE);announcementBadge.setGravity(Gravity.CENTER);announcementBadge.setMinWidth(dp(16));announcementBadge.setPadding(dp(4),0,dp(4),0);announcementBadge.setBackground(ui.background(DANGER_FILL,12));announcementBadge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);ui.tabular(announcementBadge);
        FrameLayout.LayoutParams badgePosition=new FrameLayout.LayoutParams(-2,dp(16),Gravity.TOP|Gravity.END);badgePosition.topMargin=-dp(3);badgePosition.setMarginEnd(-dp(4));announcementButton.addView(announcementBadge,badgePosition);renderAnnouncements();
        toolbar.addView(announcementButton,ui.size(44,44));View spacer=new View(this);toolbar.addView(spacer,ui.size(10,1));
        FrameLayout settingsButton=(FrameLayout)ui.iconButton("settings",L10n.tr("设置"),this::settings);settingsButton.setClipChildren(false);settingsUpdateButton=settingsButton;
        View updateBadge=ui.statusDot(ui.statusRed,10);
        GradientDrawable updateRing=(GradientDrawable)updateBadge.getBackground();
        updateRing.setStroke(dp(1.5f),ui.background);
        settingsUpdateDot=updateBadge;
        FrameLayout.LayoutParams updatePosition=new FrameLayout.LayoutParams(dp(10),dp(10),Gravity.TOP|Gravity.END);updatePosition.topMargin=-dp(1);updatePosition.setMarginEnd(-dp(1));settingsButton.addView(settingsUpdateDot,updatePosition);
        toolbar.addView(settingsButton,ui.size(44,44));renderAppUpdates();
        HomeLayout layout=new HomeLayout(ui);root.addView(layout,new LinearLayout.LayoutParams(-1,0,1));LinearLayout content=layout.panels;
        LinearLayout leftColumn = column();
        leftColumn.setClipChildren(false);
        leftColumn.setClipToPadding(false);
        LinearLayout connection=column();connection.setPadding(dp(16),dp(16),dp(16),dp(16));leftColumn.addView(ui.shadowCard(connection,MobileUi.SETTINGS_CARD_RADIUS),new LinearLayout.LayoutParams(-1,-2));
        LinearLayout connectionHeader = row();
        connectionHeader.addView(text(L10n.tr("远程桌面"), 19, true), new LinearLayout.LayoutParams(0, -2, 1));
        Switch viewOnly = new Switch(this);
        viewOnly.setText(L10n.tr("仅观看"));
        ui.styleSwitch(viewOnly);
        viewOnly.setTextSize(13);
        viewOnly.setTextColor(ui.secondary);
        viewOnly.setSwitchPadding(dp(6));
        viewOnly.setMinHeight(dp(44));
        viewOnly.setChecked(connectViewOnly);
        viewOnly.setOnCheckedChangeListener((button, checked) -> connectViewOnly = checked);
        connectionHeader.addView(viewOnly, ui.size(-2, 44));
        connection.addView(connectionHeader, ui.size(-1, -2));
        ui.gap(connection, 10);
        LinearLayout entry=row();connection.addView(entry,ui.size(-1,50));
        remote=field(L10n.tr("设备 ID、IP 或域名"), InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        remote.setImeOptions(remote.getImeOptions() | android.view.inputmethod.EditorInfo.IME_FLAG_FORCE_ASCII);
        remote.setTextSize(18);remote.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));ui.tabular(remote);
        remote.setText(formatId(preferences.getString("lastRemote","")));
        entry.addView(remote,new LinearLayout.LayoutParams(0,-1,1));
        TextView connect=ui.primary(L10n.tr("连接"),()->promptConnection(id()));connect.setContentDescription(L10n.tr("连接"));LinearLayout.LayoutParams buttonParams=ui.size(92,50);buttonParams.setMarginStart(dp(10));entry.addView(connect,buttonParams);
        Runnable update=()->{connect.setEnabled(!id().isEmpty());connect.setAlpha(id().isEmpty()?.45f:1);};update.run();
        remote.addTextChangedListener(new TextWatcher(){boolean editing;public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){update.run();}public void afterTextChanged(Editable value){if(editing)return;String formatted=formatId(value.toString());if(!formatted.equals(value.toString())){editing=true;int cursor=remote.getSelectionStart(),digits=value.subSequence(0,Math.max(0,cursor)).toString().replaceAll("[^0-9]","").length();remote.setText(formatted);remote.setSelection(Math.min(formatted.length(),digits+Math.max(0,digits-1)/3));editing=false;}}});
        lanSection = column();
        lanSection.setPadding(dp(16), dp(12), dp(16), dp(12));
        ui.card(lanSection, MobileUi.SETTINGS_CARD_RADIUS);
        LinearLayout.LayoutParams lanParams = new LinearLayout.LayoutParams(-1, -2);
        lanParams.topMargin = dp(12);
        leftColumn.addView(lanSection, lanParams);
        content.addView(leftColumn, new LinearLayout.LayoutParams(-1, -2));
        renderLanDevices();
        int panelInset = dp(16);
        int scrollGutter = dp(6);
        LinearLayout recent = column();
        recent.setPadding(panelInset - scrollGutter, panelInset, panelInset - scrollGutter, panelInset);
        ui.card(recent,MobileUi.SETTINGS_CARD_RADIUS);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,0,1);p.topMargin=dp(16);content.addView(recent,p);
        JSONArray records=history.list(serverKey());recentPresence.watch(records,android.os.SystemClock.elapsedRealtime());LinearLayout heading=row();heading.addView(text(L10n.tr("最近连接"),18,true),new LinearLayout.LayoutParams(0,-2,1));
        if(!serverKey().equals(recentFilterServer)){recentFilter=null;recentFilterServer=serverKey();}
        if(records.length()>0){
            recentCount=text("",12,false);recentCount.setTextColor(ui.secondary);ui.tabular(recentCount);recentCount.setPaddingRelative(0,0,dp(8),0);heading.addView(recentCount);
            recentFilterButton=text("",13,false);
            recentFilterButton.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            recentFilterButton.setTextColor(ui.ink);
            recentFilterButton.setSingleLine();recentFilterButton.setEllipsize(TextUtils.TruncateAt.END);
            recentFilterButton.setMaxWidth(dp(132));
            recentFilterButton.setGravity(Gravity.CENTER_VERTICAL);
            recentFilterButton.setCompoundDrawablesRelative(null,null,ui.iconDrawable("chevron_down",ui.secondary,14),null);
            recentFilterButton.setCompoundDrawablePadding(dp(4));
            recentFilterButton.setBackground(new InsetDrawable(ui.pillBackground(ui.secondaryFill,ui.line,10),0,dp(5),0,dp(5)));
            // InsetDrawable 会把 View padding 重置为 inset 值，必须在 setBackground 之后显式补回横向内边距
            recentFilterButton.setPadding(dp(12),dp(5),dp(10),dp(5));
            MobileUi.applyPressFeedback(recentFilterButton);
            recentFilterButton.setOnClickListener(v->showRecentFilter());
            heading.addView(recentFilterButton,ui.size(-2,44));
        }
        heading.setPadding(scrollGutter, 0, scrollGutter, 0);
        recent.addView(heading);
        if(records.length()==0){
            LinearLayout empty = column();
            empty.setPadding(scrollGutter, 0, scrollGutter, 0);
            empty.setGravity(Gravity.CENTER);recent.addView(empty,new LinearLayout.LayoutParams(-1,0,1));empty.addView(ui.icon("history",ui.mutedIcon),ui.size(32,32));ui.gap(empty,12);
            TextView emptyTitle=text(L10n.tr("还没有连接记录"),16,true);emptyTitle.setGravity(Gravity.CENTER);empty.addView(emptyTitle);ui.gap(empty,6);TextView hint=text(L10n.tr("成功连接后，这里会显示最近的远程设备。"),13,false);hint.setTextColor(ui.secondary);hint.setGravity(Gravity.CENTER);empty.addView(hint);
        }else{
            ui.gap(recent,12);
            ScrollView scroll = new ScrollView(this) {
                private float lastY;
                @Override public boolean dispatchTouchEvent(MotionEvent ev) {
                    int action = ev.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) {
                        lastY = ev.getY();
                        if (canScrollVertically(-1) || canScrollVertically(1)) {
                            getParent().requestDisallowInterceptTouchEvent(true);
                        }
                    } else if (action == MotionEvent.ACTION_MOVE) {
                        float dy = ev.getY() - lastY;
                        if (Math.abs(dy) >= 0.5f) {
                            lastY = ev.getY();
                            boolean scrollingDown = dy > 0;
                            boolean canMove = scrollingDown ? canScrollVertically(-1) : canScrollVertically(1);
                            getParent().requestDisallowInterceptTouchEvent(canMove);
                        }
                    } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    return super.dispatchTouchEvent(ev);
                }
            };
            scroll.setPadding(scrollGutter, 0, scrollGutter, 0);
            ui.hideScrollbars(scroll);
            recent.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            recentGrid = column();
            scroll.addView(recentGrid);
            recentGrid.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
                int width=right-left;if(width<=0)return;
                int columns=width<dp(300)?1:Math.max(2,Math.min(4,(width+dp(12))/dp(192)));
                if(columns!=recentColumns){recentColumns=columns;view.post(()->{if(view==recentGrid)renderRecentConnections();});}
            });renderRecentConnections();
        }
        if(!message.isEmpty())pendingConnectionMessage=message;
        showConnectionMessage();
    }
    private void showConnectionMessage(){
        if(pendingConnectionMessage.isEmpty()||!foreground||isFinishing()||isDestroyed())return;
        if(connectionDialog!=null)connectionDialog.dismiss();
        connectionDialog=new AlertDialog.Builder(this).setTitle(L10n.tr("连接提示")).setMessage(pendingConnectionMessage)
                .setNeutralButton(L10n.tr("复制最近故障信息"),(d,w)->copyDiagnostics(true)).setPositiveButton(L10n.tr("确定"),null).create();
        connectionDialog.setOnDismissListener(dialog->connectionDialog=null);
        pendingConnectionMessage="";connectionDialog.show();
    }
    private String id(){String value=remote.getText().toString().trim();return value.matches("[0-9 ]+")?value.replace(" ",""):value;}
    static String formatId(String value) {
        String target = value.replace(" ", "");
        return target.matches("[0-9]{1,9}") ? target.replaceAll("(.{3})(?=.)", "$1 ") : value;
    }
    private void renderRecentConnections(){
        if(recentGrid==null)return;
        JSONArray all = history.list(serverKey());
        if (recentFilter != null && !recentFilter.isEmpty() && !RecentConnections.availableGroups(all).contains(recentFilter)) {
            recentFilter = null;
        }
        JSONArray records = recentPresence.ordered(all, android.os.SystemClock.elapsedRealtime());
        if (recentFilter != null) {
            JSONArray filtered = new JSONArray();
            for (int i = 0; i < records.length(); i++) {
                JSONObject item = records.optJSONObject(i);
                Set<String> groups = RecentConnections.groups(item);
                if (recentFilter.isEmpty() ? groups.isEmpty() : groups.contains(recentFilter)) filtered.put(item);
            }
            records = filtered;
        }
        recentCount.setText(L10n.format("{0} 台设备",records.length()));
        recentFilterButton.setText(recentGroupLabel(recentFilter));
        recentFilterButton.setContentDescription(L10n.tr("分组")+" · "+recentGroupLabel(recentFilter));
        recentGrid.removeAllViews();previewCards.clear();
        if(records.length()==0){
            TextView empty=text(L10n.tr("该分组暂无近期连接"),14,false);
            empty.setGravity(Gravity.CENTER);empty.setTextColor(ui.secondary);recentGrid.addView(empty,ui.size(-1,72));
        }
        for(int i=0;i<records.length();i+=recentColumns){LinearLayout line=row();line.setGravity(Gravity.TOP);recentGrid.addView(line);for(int j=i;j<i+recentColumns;j++){View card=j<records.length()?recentCard(records.optJSONObject(j)):new View(this);LinearLayout.LayoutParams cell=new LinearLayout.LayoutParams(0,-2,1);if(j>i)cell.setMarginStart(dp(12));line.addView(card,cell);}ui.gap(recentGrid,12);}
    }
    private String recentGroupLabel(String filter) {
        if (filter == null) return L10n.tr("全部设备");
        return filter.isEmpty() ? L10n.tr("未分组") : filter;
    }
    private void showRecentFilter() {
        String server = serverKey();
        List<String> filters = new ArrayList<>();
        filters.add(null);
        filters.add("");
        String[] groups = RecentConnections.availableGroups(history.list(server)).toArray(new String[0]);
        java.util.Collections.addAll(filters, groups);
        String[] labels = new String[filters.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = recentGroupLabel(filters.get(i));
        AlertDialog.Builder picker = new AlertDialog.Builder(this).setTitle(L10n.tr("分组"))
            .setSingleChoiceItems(labels, filters.indexOf(recentFilter), (dialog, index) -> {
                if (!server.equals(serverKey())) return;
                recentFilter = filters.get(index);
                dialog.dismiss();
                renderRecentConnections();
            });
        if (groups.length > 0) {
            picker.setNeutralButton(L10n.tr("删除分组"), (dialog, which) ->
                new AlertDialog.Builder(this).setTitle(L10n.tr("删除分组"))
                    .setItems(groups, (list, index) -> confirmDeleteGroup(server, groups[index]))
                    .setNegativeButton(L10n.tr("取消"), null).show());
        }
        picker.show();
    }
    private void confirmDeleteGroup(String server, String group) {
        new AlertDialog.Builder(this).setTitle(group).setMessage(L10n.tr("组内设备和连接记录将保留。"))
            .setNegativeButton(L10n.tr("取消"), null)
            .setPositiveButton(L10n.tr("删除分组"), (dialog, which) -> {
                if (!server.equals(serverKey())) return;
                if (!history.deleteGroup(server, group)) toast(L10n.tr("保存失败，请重试"));
                renderRecentConnections();
            }).show();
    }
    private View recentCard(JSONObject item){
        if(item==null)return new View(this);String id=item.optString("id"),platform=item.optString("platform");
        LinearLayout card=column();ui.card(card,14);FrameLayout preview=new FrameLayout(this){@Override protected void onMeasure(int w,int h){super.onMeasure(w,MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w)*9/16,MeasureSpec.EXACTLY));}};
        preview.setBackgroundColor(ui.dark?0xFF1A1B20:0xFFF0F0F5);
        LinearLayout placeholder=column();placeholder.setGravity(Gravity.CENTER);
        placeholder.addView(ui.icon("desktop",ui.mutedIcon),ui.size(22,22));
        ui.gap(placeholder,5);
        TextView label=text(platform.equals("windows")?"Windows":platform.equals("macos")?"macOS":platform.equals("linux")?"Linux":L10n.tr("远程电脑"),12,false);
        label.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        label.setGravity(Gravity.CENTER);label.setTextColor(ui.secondary);
        placeholder.addView(label);
        preview.addView(placeholder,new FrameLayout.LayoutParams(-1,-1));card.addView(preview,ui.size(-1,80));
        ImageView image=new ImageView(this);image.setScaleType(ImageView.ScaleType.CENTER_CROP);image.setVisibility(View.GONE);image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);preview.addView(image,new FrameLayout.LayoutParams(-1,-1));
        String server=serverKey();Runnable load=()->{if(!image.isAttachedToWindow())return;Object binding=new Object();image.setTag(binding);image.setImageDrawable(null);image.setVisibility(View.GONE);placeholder.setVisibility(View.VISIBLE);
            previews.load(server,id,bitmap->{if(image.getTag()!=binding||!image.isAttachedToWindow()){if(bitmap!=null)bitmap.recycle();return;}if(bitmap!=null){image.setImageBitmap(bitmap);image.setVisibility(View.VISIBLE);placeholder.setVisibility(View.GONE);}});};previewCards.add(load);image.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){public void onViewAttachedToWindow(View view){load.run();}public void onViewDetachedFromWindow(View view){image.setTag(null);}});if(image.isAttachedToWindow())load.run();
        Runnable actions=()->showRecentActions(server,item);
        GradientDrawable capsule = ui.pillBackground(ui.dark ? 0xD8121215 : 0xE6FFFFFF, ui.line, 9);
        ImageButton more = new ImageButton(this);
        more.setImageResource(R.drawable.ic_more_horizontal);
        more.setScaleType(ImageView.ScaleType.CENTER);
        more.setBackground(new InsetDrawable(capsule, dp(9), dp(13.5f), dp(9), dp(13.5f)));
        more.setPadding(0, 0, 0, 0);
        more.setColorFilter(ui.ink);
        more.setContentDescription(L10n.tr("更多操作"));
        MobileUi.applyPressFeedback(more);
        more.setOnClickListener(v -> actions.run());
        preview.addView(more, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP | Gravity.END));
        ui.divider(card);
        String title=RecentConnections.displayName(item);
        LinearLayout caption=column();caption.setPadding(dp(10),dp(10),dp(10),dp(10));
        TextView name=text(title,14,true);name.setSingleLine();name.setEllipsize(TextUtils.TruncateAt.END);caption.addView(name);ui.gap(caption,4);
        Set<String> groups=RecentConnections.groups(item);
        if(!groups.isEmpty()){
            TextView groupNames=text(TextUtils.join(" · ",groups),11,false);groupNames.setTextColor(ui.secondary);
            groupNames.setSingleLine();groupNames.setEllipsize(TextUtils.TruncateAt.END);caption.addView(groupNames);ui.gap(caption,4);
        }
        LinearLayout details=row();
        TextView detail=text(id.contains(":") ? id : "ID "+id,11,false);
        detail.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL));ui.tabular(detail);
        detail.setTextColor(ui.secondary);detail.setSingleLine();detail.setEllipsize(TextUtils.TruncateAt.END);
        details.addView(detail,new LinearLayout.LayoutParams(0,-2,1));
        boolean hasPassword=RecentConnections.canUseSavedPassword(item);
        if(hasPassword){View key=ui.icon("key",ui.mutedIcon);key.setContentDescription(L10n.tr("已保存密码"));LinearLayout.LayoutParams keySize=ui.size(12,12);keySize.setMarginStart(dp(4));details.addView(key,keySize);}
        boolean lanMatched=lanDiscovery!=null&&lanDiscovery.matchRecent(item)!=null;
        boolean online=recentPresence.isOnline(id,android.os.SystemClock.elapsedRealtime());
        String availability=lanMatched?L10n.tr("局域网"):id.contains(":")?"IP":online?L10n.tr("在线"):L10n.tr("离线");
        int dotColor=lanMatched?ui.blue:id.contains(":")?ui.secondary:online?ui.statusGreen:ui.mutedIcon;
        View dot=ui.statusDot(dotColor,6);
        LinearLayout.LayoutParams dotLp=ui.size(6,6);dotLp.setMarginStart(dp(6));
        details.addView(dot,dotLp);
        TextView presence=text(availability,11,false);
        presence.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        presence.setSingleLine();presence.setTextColor(lanMatched?ui.blue:online?ui.green:ui.secondary);
        LinearLayout.LayoutParams presenceSize=ui.size(-2,-2);presenceSize.setMarginStart(dp(4));
        details.addView(presence,presenceSize);
        caption.addView(details);card.addView(caption);
        card.setContentDescription(L10n.tr("连接 ")+title+"，ID "+id+(hasPassword?L10n.tr("，已保存密码"):"")+"，"+availability);card.setClickable(true);card.setFocusable(true);
        MobileUi.applyPressFeedback(card);
        card.setOnClickListener(v->promptConnection(id));
        card.setOnLongClickListener(v->{actions.run();return true;});return card;
    }
    private void showRecentActions(String server, JSONObject item) {
        String id = item.optString("id");
        List<String> actions = new ArrayList<>(Arrays.asList("仅观看", "远程开机", "修改名称", "修改分组", "修改连接密码"));
        if (RecentConnections.supportsWindowsUnlock(item)) actions.add("修改锁屏密码");
        actions.add("删除记录");
        String[] labels = actions.stream().map(L10n::tr).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle(RecentConnections.displayName(item)).setItems(labels, (dialog, index) -> {
            switch (actions.get(index)) {
                case "仅观看": promptConnection(id, true); break;
                case "远程开机": showWake(server, id); break;
                case "修改名称": editRecentDevice(server, item, false); break;
                case "修改分组": editRecentDevice(server, item, true); break;
                case "修改连接密码": editRecentPassword(server, item, false); break;
                case "修改锁屏密码": editRecentPassword(server, item, true); break;
                case "删除记录": history.delete(server, id); home(""); break;
            }
        }).show();
    }
    private AlertDialog wakeDialog;
    private JSONObject wakeOffer;

    private void showWake(String server, String id) {
        if (!hasNetworkConsent()) { consent(() -> showWake(server, id)); return; }
        if (!foreground || !server.equals(serverKey())) return;
        JSONObject item = history.find(server, id);
        if (item == null) return;
        if (!id.contains(":")) ensureSignaling();
        LinearLayout fields = column();
        fields.setPadding(dp(22), dp(12), dp(22), dp(4));
        TextView wakeHeader = text(RecentConnections.displayName(item) + " · " + id, 14, true);
        ui.tabular(wakeHeader);
        fields.addView(wakeHeader);
        EditText mac = field("MAC", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText ip = field("IPv4", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText proxy = field("ID", InputType.TYPE_CLASS_NUMBER);
        ui.tabular(mac);ui.tabular(ip);ui.tabular(proxy);
        mac.setText(item.optString("wakeMac"));
        ip.setText(item.optString("wakeIp"));
        proxy.setText(item.optString("wakeProxy"));
        ui.gap(fields, 12);
        fields.addView(mac, ui.size(-1, 48));
        ui.gap(fields, 8);
        fields.addView(ip, ui.size(-1, 48));
        if (!id.contains(":")) {
            ui.gap(fields, 12);
            TextView proxyLabel = text(L10n.tr("唤醒代理 ID（留空则本地发送）"), 13, false);
            proxyLabel.setTextColor(ui.secondary);
            fields.addView(proxyLabel);
            ui.gap(fields, 6);
            fields.addView(proxy, ui.size(-1, 48));
        }
        ui.gap(fields, 6);
        CheckBox connect = new CheckBox(this);
        connect.setText(L10n.tr("上线后自动连接"));
        connect.setTextColor(ui.ink);
        connect.setButtonTintList(ColorStateList.valueOf(ui.blue));
        fields.addView(connect);
        TextView status = text("", 13, false);
        status.setTextColor(ui.secondary);
        fields.addView(status);
        ScrollView scroll = new ScrollView(this);
        ui.hideScrollbars(scroll);
        scroll.addView(fields);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(L10n.tr("远程开机"))
                .setView(scroll).setNegativeButton(L10n.tr("取消"), null)
                .setNeutralButton(L10n.tr("保存"), null)
                .setPositiveButton(L10n.tr("远程开机"), null).create();
        wakeDialog = dialog;
        dialog.setOnDismissListener(d -> { if (wakeDialog == dialog) wakeDialog = null; });
        dialog.show();
        class Request {
            long wakeToken;
            void busy(boolean value) {
                for (View input : new View[]{mac, ip, proxy, connect, dialog.getButton(AlertDialog.BUTTON_POSITIVE),
                        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)}) input.setEnabled(!value);
            }
            void run(String action) {
                if (wakeDialog != dialog || !dialog.isShowing()) return;
                if (!foreground || !hasNetworkConsent() || !server.equals(serverKey())) { dialog.dismiss(); return; }
                if (!action.equals("poll")) wakeToken = android.os.SystemClock.elapsedRealtimeNanos();
                busy(true);
                JSONObject command = new JSONObject();
                try {
                    command.put("action", action).put("id", id).put("token", wakeToken)
                            .put("mac", mac.getText().toString().trim()).put("ip", ip.getText().toString().trim())
                            .put("proxy", proxy.getText().toString().trim())
                            .put("online", recentPresence.isOnline(id, android.os.SystemClock.elapsedRealtime()));
                } catch (org.json.JSONException ignored) { busy(false); return; }
                NativeSession.wake(signaling, mainHandler, command, result -> {
                    if (wakeDialog != dialog || !dialog.isShowing() || !foreground || !server.equals(serverKey())) return;
                    if (result.optLong("token", -1) != wakeToken) { dialog.dismiss(); return; }
                    if (result.optBoolean("saved")) {
                        history.wakeProfile(server, id, result, false);
                        if (action.equals("save")) { dialog.dismiss(); renderRecentConnections(); return; }
                        if (result.optBoolean("busy")) recentPresence.refreshAfterWake(id, android.os.SystemClock.elapsedRealtime());
                    }
                    status.setText(L10n.tr(result.optString("status")));
                    if (result.optBoolean("busy")) mainHandler.postDelayed(() -> run("poll"), 1000);
                    else if (result.optBoolean("ready") && connect.isChecked()) {
                        dialog.dismiss();
                        promptConnection(id);
                    } else busy(false);
                });
            }
        }
        Request request = new Request();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> request.run("start"));
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> request.run("save"));
    }
    private void editRecentPassword(String server, JSONObject item, boolean lock) {
        String id = item.optString("id");
        LinearLayout fields = column();
        fields.setPadding(dp(22), dp(12), dp(22), dp(4));
        TextView pwdHeader = text(RecentConnections.displayName(item) + " · " + id, 13, false);
        pwdHeader.setTextColor(ui.secondary);ui.tabular(pwdHeader);
        fields.addView(pwdHeader);
        ui.gap(fields, 12);
        EditText password = field(lock ? L10n.tr("Windows 账号密码") : L10n.tr("访问密码"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        fields.addView(password, ui.size(-1, 48));
        CheckBox blank = blankAccountOption(password);
        if (lock && "windows".equals(item.optString("platform"))) fields.addView(blank);
        ui.gap(fields, 8);
        String hint = lock ? (item.optBoolean("remember") ? L10n.tr("保存在本机，供解锁此设备上的账号时使用。")
                : L10n.tr("下次连接时请勾选「保存密码」，才能使用锁屏密码。"))
                : (id.contains(":") ? L10n.tr("访问密码必须为 6 位英文字母或数字，区分大小写。")
                : L10n.tr("请输入 1–6 位英文字母或数字密码"));
        TextView hintView = text(hint, 12, false);
        hintView.setTextColor(ui.secondary);
        fields.addView(hintView);
        ScrollView scroll = new ScrollView(this);
        ui.hideScrollbars(scroll);
        scroll.addView(fields);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(lock ? L10n.tr("修改锁屏密码") : L10n.tr("修改连接密码"))
                .setView(scroll).setNegativeButton(L10n.tr("取消"), null)
                .setPositiveButton(L10n.tr("保存"), null).create();
        dialog.setOnDismissListener(d -> password.setText(""));
        if (dialog.getWindow() != null) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            if (!server.equals(serverKey())) { dialog.dismiss(); return; }
            String error = history.editPassword(server, id, lock, password.getText().toString(), blank.isChecked());
            if (!error.isEmpty()) { toast(error); return; }
            dialog.dismiss();
            renderRecentConnections();
        });
    }
    private CheckBox blankAccountOption(EditText password) {
        CheckBox blank = new CheckBox(this);
        blank.setText(L10n.tr("此账号未设置密码"));
        blank.setTextColor(ui.ink);
        blank.setButtonTintList(ColorStateList.valueOf(ui.blue));
        blank.setOnCheckedChangeListener((button, checked) -> {
            password.setEnabled(!checked);
            if (checked) password.setText("");
        });
        return blank;
    }
    private void editRecentDevice(String server, JSONObject item, boolean editGroups) {
        String id = item.optString("id");
        String title = RecentConnections.displayName(item);
        LinearLayout fields = column();
        fields.setPadding(dp(22), dp(12), dp(22), 0);
        TextView deviceSub = text(editGroups ? title + " · ID " + id : "ID " + id, 13, false);
        deviceSub.setTextColor(ui.secondary);ui.tabular(deviceSub);
        fields.addView(deviceSub);
        ui.gap(fields, 10);
        EditText input = field(editGroups ? L10n.tr("新建分组（可选）") : item.optString("name", id), InputType.TYPE_CLASS_TEXT);
        Set<String> selected = RecentConnections.groups(item);
        if (editGroups) {
            addGroupChoices(fields, input, selected, RecentConnections.availableGroups(history.list(server)));
        } else {
            input.setText(title);
            input.setSelectAllOnFocus(true);
        }
        fields.addView(input, ui.size(-1, 48));
        ScrollView scroll = new ScrollView(this);
        ui.hideScrollbars(scroll);
        scroll.addView(fields);
        new AlertDialog.Builder(this).setTitle(editGroups ? L10n.tr("修改分组") : L10n.tr("修改名称"))
            .setView(scroll).setNegativeButton(L10n.tr("取消"), null)
            .setPositiveButton(L10n.tr("保存"), (dialog, which) -> {
                String value = input.getText().toString().trim();
                if (editGroups) {
                    if (!value.isEmpty()) selected.add(value);
                    history.edit(server, id, null, selected);
                } else {
                    history.edit(server, id, value, null);
                }
                renderRecentConnections();
            }).show();
    }
    private void addGroupChoices(LinearLayout fields, EditText input, Set<String> selected, Set<String> groups) {
        CheckBox ungrouped = new CheckBox(this);
        ungrouped.setText(L10n.tr("未分组"));
        ungrouped.setTextColor(ui.ink);
        ungrouped.setButtonTintList(ColorStateList.valueOf(ui.blue));
        fields.addView(ungrouped);
        Runnable updateUngrouped = () -> ungrouped.setChecked(selected.isEmpty() && input.getText().toString().trim().isEmpty());
        List<CheckBox> choices = new ArrayList<>();
        for (String group : groups) {
            CheckBox choice = new CheckBox(this);
            choice.setText(group);
            choice.setTextColor(ui.ink);
            choice.setButtonTintList(ColorStateList.valueOf(ui.blue));
            choice.setChecked(selected.contains(group));
            choice.setOnClickListener(v -> {
                if (choice.isChecked()) selected.add(group);
                else selected.remove(group);
                updateUngrouped.run();
            });
            fields.addView(choice);
            choices.add(choice);
        }
        ungrouped.setOnClickListener(v -> {
            selected.clear();
            for (CheckBox choice : choices) choice.setChecked(false);
            input.setText("");
            updateUngrouped.run();
        });
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { updateUngrouped.run(); }
            public void afterTextChanged(Editable s) {}
        });
        updateUngrouped.run();
    }
    private void promptConnection(String id){
        promptConnection(id, connectViewOnly);
    }
    private void promptConnection(String id, boolean viewOnly){
        if (session != null || (passwordDialog != null && passwordDialog.isShowing()) ||
                (privacyDialog != null && privacyDialog.isShowing())) return;
        hideKeyboard();
        final String target = id.matches("[0-9]{9}") ? id : NativeSession.directEndpoint(id);
        if (target.isEmpty()) { remote.setError(L10n.tr("请输入设备 ID、IP 或域名")); remote.requestFocus(); return; }
        if (!target.equals(id())) remote.setText(formatId(target));
        if(!preferences.getBoolean("networkConsent",false)){consent(()->connectOrPrompt(target, viewOnly));return;}connectOrPrompt(target, viewOnly);
    }
    private void clearLanFallback(){
        lanPreferredActive=false;
        lanFallbackUsed=false;
        lanOriginId="";
        lanFallbackId="";
        lanFallbackSecret="";
        lanFallbackSaved=false;
        lanFallbackViewOnly=false;
        lanFallbackRemember=false;
    }
    private boolean tryLanFallback(String reason){
        if(!lanPreferredActive||lanFallbackUsed||lanFallbackId.isEmpty()||session==null||ready)return false;
        if(reason==null||reason.isEmpty())return false;
        // 仅在网络/直连失败时回退至外网 ID 通道；单次连接严格只回退一次，避免循环。
        String fallbackId=lanFallbackId;
        String fallbackSecret=lanFallbackSecret;
        boolean fallbackSaved=lanFallbackSaved;
        boolean fallbackViewOnly=lanFallbackViewOnly;
        boolean fallbackRemember=lanFallbackRemember;
        lanPreferredActive=false;
        lanFallbackUsed=true;
        lanOriginId="";
        lanFallbackId="";
        lanFallbackSecret="";
        lanFallbackSaved=false;
        lanFallbackViewOnly=false;
        lanFallbackRemember=false;
        if(session!=null){session.close();session=null;}
        if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}
        rememberPassword=fallbackRemember;
        expectedHostKey="";
        toast(L10n.tr("局域网直连未就绪，已切换远程通道"));
        begin(fallbackId,fallbackSecret,fallbackSaved,fallbackViewOnly);
        return true;
    }
    private void onLanDiscoveryChanged(){
        if(!foreground||!"home".equals(page)||session!=null)return;
        renderLanDevices();
        mainHandler.removeCallbacks(lanRecentRefreshRunnable);
        mainHandler.postDelayed(lanRecentRefreshRunnable, 280);
    }
    private void renderLanDevices(){
        if(lanSection==null)return;
        lanSection.removeAllViews();
        boolean consent=preferences.getBoolean("networkConsent",false);
        boolean signalOnline=consent&&signalError.isEmpty()&&signalState==1;
        List<LanDeviceDiscovery.LanPeer> peers=(!consent||lanDiscovery==null)?new ArrayList<>():lanDiscovery.peers();
        LinearLayout header=row();
        LinearLayout titleWrap=row();
        titleWrap.setGravity(Gravity.CENTER_VERTICAL);
        titleWrap.addView(ui.icon("globe",(!signalOnline&&!peers.isEmpty())?ui.blue:ui.secondary),ui.size(16,16));
        View iconGap=new View(this);titleWrap.addView(iconGap,ui.size(8,1));
        TextView title=text(L10n.tr("局域网设备"),15,true);titleWrap.addView(title);
        if(!signalOnline&&!peers.isEmpty()){
            TextView badge=text(L10n.tr("局域网直连可用"),11,false);
            badge.setTextColor(ui.blue);
            badge.setBackground(ui.pillBackground(ui.dark?0x260A84FF:0x1A0071E3,ui.line,999));
            badge.setPadding(dp(8),dp(2),dp(8),dp(2));
            LinearLayout.LayoutParams blp=ui.size(-2,-2);blp.setMarginStart(dp(8));
            titleWrap.addView(badge,blp);
        }
        header.addView(titleWrap,new LinearLayout.LayoutParams(0,-2,1));
        TextView refresh=ui.action(L10n.tr("刷新"),ui.blue,()->{
            if(!hasNetworkConsent()){consent(this::renderLanDevices);return;}
            if(lanDiscovery!=null)lanDiscovery.refresh();
        });
        refresh.setTextSize(13);
        refresh.setPadding(dp(10),dp(6),dp(10),dp(6));
        header.addView(refresh,ui.size(-2,36));
        lanSection.addView(header);
        if(peers.isEmpty()){
            ui.gap(lanSection,4);
            String msg=!consent?L10n.tr("授权网络权限后可自动发现局域网设备")
                    :(lanDiscovery!=null&&lanDiscovery.isScanning())?L10n.tr("正在搜索同一局域网内的电脑…")
                    :L10n.tr("未发现局域网设备");
            TextView empty=text(msg,12,false);empty.setTextColor(ui.secondary);lanSection.addView(empty);
            return;
        }
        ui.gap(lanSection,8);
        String server=serverKey();
        for(int i=0;i<peers.size();i++){
            if(i>0)ui.divider(lanSection);
            LanDeviceDiscovery.LanPeer peer=peers.get(i);
            LinearLayout itemRow=row();
            itemRow.setPadding(0,dp(10),0,dp(10));
            itemRow.setGravity(Gravity.CENTER_VERTICAL);
            itemRow.addView(ui.icon("desktop",ui.ink),ui.size(20,20));
            LinearLayout meta=column();
            LinearLayout.LayoutParams mlp=new LinearLayout.LayoutParams(0,-2,1);mlp.setMarginStart(dp(10));
            TextView name=text(peer.hostName.isEmpty()?peer.endpoint:peer.hostName,14,true);
            name.setSingleLine();name.setEllipsize(TextUtils.TruncateAt.END);
            meta.addView(name);
            String platLabel=peer.platform.equals("windows")?"Windows":peer.platform.equals("macos")?"macOS":peer.platform.equals("linux")?"Linux":L10n.tr("远程电脑");
            TextView sub=text(platLabel+" · "+peer.endpoint,12,false);
            sub.setTextColor(ui.secondary);ui.tabular(sub);sub.setSingleLine();sub.setEllipsize(TextUtils.TruncateAt.END);
            meta.addView(sub);
            itemRow.addView(meta,mlp);
            String matchedId = findMatchingRecentIdForPeer(server, peer);
            JSONObject savedEntry=history.find(server, matchedId.isEmpty() ? peer.endpoint : matchedId);
            if(RecentConnections.canUseSavedPassword(savedEntry)){
                View key=ui.icon("key",ui.blue);
                key.setContentDescription(L10n.tr("已保存密码"));
                LinearLayout.LayoutParams klp=ui.size(14,14);klp.setMarginEnd(dp(6));
                itemRow.addView(key,klp);
            }
            itemRow.addView(ui.icon("chevron_right",ui.mutedIcon),ui.size(16,16));
            itemRow.setClickable(true);itemRow.setFocusable(true);MobileUi.applyPressFeedback(itemRow);
            itemRow.setOnClickListener(v->promptConnection(matchedId.isEmpty() ? peer.endpoint : matchedId));
            lanSection.addView(itemRow);
        }
    }
    private String findMatchingRecentIdForPeer(String server, LanDeviceDiscovery.LanPeer peer){
        if(peer==null||peer.deviceIdHash.isEmpty())return "";
        JSONArray list=history.list(server);
        for(int i=0;i<list.length();i++){
            JSONObject item=list.optJSONObject(i);
            if(item==null)continue;
            String id=item.optString("id");
            if(id.matches("[0-9]{9}")&&peer.deviceIdHash.equals(LanDeviceDiscovery.sha256Prefix16(id))){
                return id;
            }
        }
        return "";
    }
    private void connectOrPrompt(String id, boolean viewOnly){
        String server = serverKey();
        clearLanFallback();
        JSONObject item = history.find(server, id);
        if (hasNetworkConsent() && id.matches("[0-9]{9}") && lanDiscovery != null) {
            LanDeviceDiscovery.LanPeer peer = lanDiscovery.matchByDeviceId(id);
            if (peer != null) {
                JSONObject lanItem = history.find(server, peer.endpoint);
                String stored = "";
                try { stored = history.password(server, lanItem); } catch (Exception ignored) {}
                if (stored.isEmpty()) {
                    try { stored = history.password(server, item); } catch (Exception ignored) {}
                }
                if (!stored.isEmpty()) {
                    rememberPassword = true;
                    expectedHostKey = RecentConnections.fingerprint(lanItem);
                    lanPreferredActive = true;
                    lanFallbackUsed = false;
                    lanOriginId = id;
                    lanFallbackId = id;
                    lanFallbackSecret = stored;
                    lanFallbackSaved = true;
                    lanFallbackViewOnly = viewOnly;
                    lanFallbackRemember = true;
                    begin(peer.endpoint, stored, true, viewOnly);
                    return;
                }
            }
        }
        String connectTarget = id;
        if (hasNetworkConsent() && id.contains(":") && lanDiscovery != null) {
            LanDeviceDiscovery.LanPeer peer = lanDiscovery.matchRecent(item);
            if (peer != null && !peer.endpoint.equalsIgnoreCase(id)) {
                connectTarget = peer.endpoint;
            }
        }
        expectedHostKey = RecentConnections.fingerprint(item);
        String stored;
        try{stored=history.password(server,item);}catch(Exception error){passwordSheet(connectTarget,L10n.tr("已保存密码无法读取，请重新输入"),true,viewOnly);return;}
        if(!stored.isEmpty()){
            rememberPassword=true;
            if(!connectTarget.equals(id)){lanOriginId=id;lanFallbackId=id;lanFallbackSecret=stored;lanFallbackSaved=true;lanFallbackViewOnly=viewOnly;lanFallbackRemember=true;lanPreferredActive=true;lanFallbackUsed=false;}
            begin(connectTarget,stored,true,viewOnly);return;
        }
        boolean remember = item != null && item.optBoolean("remember");
        String error = RecentConnections.canUseSavedPassword(item) ? L10n.tr("已保存的密码未能保留，请重新输入一次") : "";
        passwordSheet(connectTarget, error, remember, viewOnly);
    }
    private void consent(Runnable accepted){
        if(privacyDialog!=null&&privacyDialog.isShowing())return;
        Dialog dialog=new PrivacyConsentDialog(this,ui,()->{
            preferences.edit().putBoolean("networkConsent",true).apply();appUpdates.setEnabled(foreground);renderSignaling();ensureSignaling();
            if(foreground&&"home".equals(page)&&session==null&&lanDiscovery!=null)lanDiscovery.start();
            renderLanDevices();
            accepted.run();
        });
        privacyDialog=dialog;dialog.setOnDismissListener(d->{if(privacyDialog==dialog)privacyDialog=null;});dialog.show();
    }
    private void passwordSheet(String id,String error,boolean rememberDefault,boolean viewOnly){
        Dialog dialog=new Dialog(this);passwordDialog=dialog;LinearLayout sheet=column();sheet.setPadding(dp(20),dp(10),dp(20),dp(20));ui.card(sheet,20);
        View handle=new View(this);handle.setBackground(ui.background(ui.mutedIcon,3));handle.setAlpha(.5f);LinearLayout.LayoutParams hp=ui.size(36,4);hp.gravity=Gravity.CENTER;sheet.addView(handle,hp);ui.gap(sheet,16);
        LinearLayout header=row(),titles=column();titles.addView(text(L10n.tr("连接远程桌面"),20,true));ui.gap(titles,4);TextView subtitle=text(id.contains(":") ? id : L10n.format("对端 ID  {0}",id),14,false);subtitle.setTextColor(ui.secondary);ui.tabular(subtitle);titles.addView(subtitle);header.addView(titles,new LinearLayout.LayoutParams(0,-2,1));header.addView(ui.iconButton("close",L10n.tr("关闭"),dialog::dismiss),ui.size(44,44));sheet.addView(header);ui.gap(sheet,16);
        if(!error.isEmpty()&&!id.contains(":"))sheet.addView(ui.action(L10n.tr("复制最近故障信息"),ui.blue,()->copyDiagnostics(true)));
        LinearLayout passwordRow=row();passwordRow.setBackground(ui.pillBackground(ui.input,ui.line,12));EditText password=field(L10n.tr(id.contains(":") ? "IP 直连密码" : "访问密码"),InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);password.setBackgroundColor(Color.TRANSPARENT);passwordRow.addView(password,new LinearLayout.LayoutParams(0,dp(50),1));
        FrameLayout eye=new FrameLayout(this);MobileUi.Icon eyeIcon=ui.icon("eye",ui.secondary);eye.addView(eyeIcon,new FrameLayout.LayoutParams(dp(18),dp(18),Gravity.CENTER));eye.setContentDescription(L10n.tr("显示密码"));eye.setClickable(true);eye.setFocusable(true);MobileUi.applyPressFeedback(eye);
        eye.setOnClickListener(v->{boolean hidden=password.getTransformationMethod()!=null;password.setTransformationMethod(hidden?null:PasswordTransformationMethod.getInstance());eyeIcon.setName(hidden?"eye_off":"eye");password.setSelection(password.length());});
        passwordRow.addView(eye,ui.size(44,44));sheet.addView(passwordRow);ui.gap(sheet,16);
        LinearLayout save=row(),saveText=column();saveText.addView(text(L10n.tr("保存密码"),15,true));ui.gap(saveText,3);TextView security=text(L10n.tr("密码将加密保存在本机 Android Keystore 中"),12,false);security.setTextColor(ui.secondary);saveText.addView(security);save.addView(saveText,new LinearLayout.LayoutParams(0,-2,1));Switch remember=new Switch(this);ui.styleSwitch(remember);remember.setContentDescription(L10n.tr("保存密码"));save.addView(remember);sheet.addView(save);
        remember.setChecked(rememberDefault);
        ui.gap(sheet,16);TextView connect=ui.primary(L10n.tr("连接"),()->{
            if (!dialog.isShowing() || session != null) return;
            String secret=password.getText().toString();
            String cleaned=secret.replace("-","").replace(" ","");
            boolean isInvite=id.contains(":")&&cleaned.matches("[a-zA-Z0-9]{8}");
            boolean validDirect=!id.contains(":")||secret.matches("[a-zA-Z0-9]{6}")||isInvite;
            if(secret.isEmpty()||secret.length()>128||secret.contains("@")||!validDirect){password.setError(L10n.tr("请输入有效访问密码"));return;}
            String finalSecret=isInvite?cleaned:secret;
            rememberPassword=remember.isChecked()&&!isInvite;
            password.setText("");dialog.dismiss();begin(id,finalSecret,false,viewOnly);
        });connect.setContentDescription(L10n.tr("确认连接"));sheet.addView(connect,ui.size(-1,48));
        ScrollView scroll=new ScrollView(this);ui.hideScrollbars(scroll);scroll.addView(sheet);
        // This floating dialog uses window-managed IME resizing on all supported APIs.
        @SuppressWarnings("deprecation") int resizeMode=WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        dialog.setContentView(scroll);Window window=dialog.getWindow();if(window!=null){window.setBackgroundDrawableResource(android.R.color.transparent);window.setSoftInputMode(resizeMode);window.setDimAmount(.32f);}dialog.show();sizePasswordDialog();password.requestFocus();if(!error.isEmpty())password.setError(error);
        dialog.setOnDismissListener(d->{password.setText("");if(passwordDialog==dialog)passwordDialog=null;});
    }
    private void sizePasswordDialog(){
        if(passwordDialog==null||passwordDialog.getWindow()==null)return;
        int width=getResources().getConfiguration().screenWidthDp;
        Window window=passwordDialog.getWindow();window.setLayout(width>=600?dp(Math.min(520,width-48)):-1,-2);
        window.setGravity(width>=600?Gravity.CENTER:Gravity.BOTTOM);
    }
    private String expectedHostKey = "";
    private void begin(String id,String secret,boolean saved,boolean viewOnly){
        if (session != null) return;
        videoWidth=videoHeight=0;enteredPictureInPicture=false;
        pictureInPicture.disconnect();updatePictureInPicture();
        remoteServiceAvailable=false;
        resetRemoteVersionCheck();
        String logicalId = lanOriginId.isEmpty() ? id : lanOriginId;
        sessionDefaults = defaultsForDevice(logicalId);
        resetVideoSettings();
        previewCapture=previews.begin(serverKey(),logicalId);previewCopying=false;previewAttempts=0;
        wakeOffer=null;
        connectedRemote=id;pendingPassword=rememberPassword?secret:"";ready=false;selectedDisplay=0;hostPlatform="";keyboardProfile="";mappedKeys.clear();mappedShortcuts.clear();remoteClipboard="";displays=new JSONArray();
        if(lanOriginId.isEmpty())preferences.edit().putString("lastRemote",id).apply();
        if (!id.contains(":")) {
            ensureSignaling();
            if(signaling==null){pendingPassword="";toast(L10n.tr("请先完成联网授权"));return;}
        }
        session=new NativeSession(this,host,port,id,secret,this);
        // 记住上次静音状态，连接建立时由 NativeSession 决定是否启动音频输出。
        session.setMuted(sessionDefaults.getBoolean(MUTED, false));
        session.setViewOnly(viewOnly);
        session.windowsUnlockEnabled = rememberPassword;
        session.setUnlockForeground(foreground && resumed);
        session.expectedKey=expectedHostKey;session.savedCredential=saved;
        showProgress();
        session.start();
        if(signalState==1)session.connectAs(localIdentity);
    }
    private void showProgress(){
        Dialog dialog=new Dialog(this);progressDialog=dialog;LinearLayout card=column();ui.card(card,18);card.setGravity(Gravity.CENTER_HORIZONTAL);LinearLayout body=column();body.setGravity(Gravity.CENTER);body.setPadding(dp(24),dp(24),dp(24),dp(20));
        ProgressBar spinner=new ProgressBar(this);spinner.setIndeterminateTintList(ColorStateList.valueOf(ui.blue));body.addView(spinner,ui.size(32,32));ui.gap(body,14);TextView title=text(L10n.tr("正在连接"),18,true);title.setGravity(Gravity.CENTER);body.addView(title);ui.gap(body,6);status=text(L10n.tr(connectedRemote.contains(":") ? "正在建立安全连接…" : "正在连接信令服务器…"),14,false);status.setGravity(Gravity.CENTER);status.setTextColor(ui.secondary);status.setMinHeight(dp(36));body.addView(status);card.addView(body,ui.size(-1,-2));ui.divider(card);card.addView(ui.action(L10n.tr("取消连接"),ui.red,()->end("")),ui.size(-1,48));
        dialog.setContentView(card);dialog.setCanceledOnTouchOutside(false);dialog.setOnCancelListener(d->end(""));Window w=dialog.getWindow();if(w!=null){w.setBackgroundDrawableResource(android.R.color.transparent);w.setDimAmount(.28f);}dialog.show();if(w!=null)w.setLayout(dp(292),-2);
    }
    private void applySessionOrientation() {
        remoteOrientation.update(!isTablet() && !isInMultiWindowMode());
    }

    private void sessionScreen() {
        sessionScreen(!RemoteOrientation.enabled(sessionDefaults, preferences), -1, false);
    }

    private void sessionScreen(boolean autoLandscape) {
        sessionScreen(autoLandscape, -1, false);
    }

    private void sessionScreen(boolean autoLandscape, int savedOrientationMode, boolean initialViewOnly) {
        installRoot("session", true);
        if (savedOrientationMode >= 0) remoteOrientation.beginWithMode(savedOrientationMode, autoLandscape);
        else remoteOrientation.begin(autoLandscape, !isTablet() && !isInMultiWindowMode());
        video = new RemoteVideoView(this, session);
        cursorChanged(session.cursorShape, session.cursorBitmap, true);
        video.setSessionGestureExclusion(!isInMultiWindowMode() && !isInPictureInPictureMode());
        video.setImmersiveSession(!isInMultiWindowMode() && !isInPictureInPictureMode());
        video.setAutoCaptureDesktopMouse(sessionDefaults.getBoolean(AUTO_CAPTURE_MOUSE, false));
        video.setRelative(sessionDefaults.getBoolean("relativeMouse", true));
        video.setFixedMousePointer(sessionDefaults.getBoolean(VirtualMousePreference.FIXED_POINTER_KEY, false));
        video.setInvertWheel(sessionDefaults.getBoolean(VirtualMousePreference.INVERT_WHEEL_KEY, false));
        video.setFixedPicture(sessionDefaults.getBoolean(FIXED_PICTURE, false));
        video.setFillScreen(preferences.getBoolean("videoFillScreen", false));
        video.setViewOnly(initialViewOnly);
        if (session != null) session.setViewOnly(initialViewOnly);
        keymapOverlay = new FloatingKeymapOverlay(this, ui, keymapStore, video.mouseInput, new FloatingKeymapOverlay.Host() {
            public void key(int code, boolean down) {
                if (ready && session != null && (!down || video == null || !video.isViewOnly())) session.key(code, down);
            }
            public void pasteClipboardOneTap() { MainActivity.this.pasteClipboardOneTap(); }
            public void openClipboardDialog() { MainActivity.this.clipboard(); }
            public void openDrawer() { if (controls != null) controls.openDrawer(); }
            public void toggleKeyboard() { if (controls != null) controls.toggleKeyboard(); }
        });
        keymapOverlay.setPlatform(hostPlatform);
        keymapOverlay.attachVideo(video);
        // Video spans the full physical display (centered without notch bias), while controls stay inside safeArea.
        canvas.addView(keymapOverlay, 0, new FrameLayout.LayoutParams(-1, -1));
        Runnable syncKeymap = this::syncKeymapOverlay;
        controls = new SessionControls(this, ui, keymapStore, video::setKeyboardInset, syncKeymap, new SessionControls.Actions() {
            public void disconnect() { confirmDisconnect(); }
            public void disconnectNow() { end(""); }
            public boolean supportsDisconnectLock() {
                return ready && session != null && Boolean.FALSE.equals(session.lockOnDisconnect)
                        && !session.otherControllersConnected && !session.isViewOnly();
            }
            public void disconnectLocked() {
                if (!ready || session == null) return;
                session.disconnectLockFailed = false;
                session.requestDisconnectLock();
                if (session.lockPending()) toast(L10n.tr("正在请求锁屏…"));
                else toast(L10n.tr("锁屏未成功，请手动锁屏后再断开连接。"));
            }
            public void display() { selectDisplay(); }
            public void clipboard() { MainActivity.this.clipboard(); }
            public void pasteClipboardOneTap() { MainActivity.this.pasteClipboardOneTap(); }
            public void uploadKeymapToComputer() { MainActivity.this.uploadKeymapToComputer(); }
            public void fetchKeymapFromComputer() { MainActivity.this.fetchKeymapFromComputer(); }
            public boolean keymapSyncBusy() { return MainActivity.this.keymapSyncBusy(); }
            public void sendFile() { chooseFile(); }
            public void saveFile(java.io.File file) { saveReceivedFile(file); }
            public void secureAttention() { MainActivity.this.secureAttention(); }
            public boolean layoutTextEnabled() {
                return useLayoutText() && !session.prefersImeKeys() && !physicalKeyboard.hasShortcutModifier();
            }
            public void releasePhysicalKeys() { releaseKeys(); }
            public void keyboardMapping() {
                new KeyboardMappingDialog(MainActivity.this, preferences, mappingKey(false), mappingKey(true),
                        "macos".equals(hostPlatform), controls.swapMacCtrlCmd(), MainActivity.this::loadKeyboardMapping).show();
            }
            public boolean preImeKey(KeyEvent event){ return forwardRemoteKey(event, true); }
            public void toggleMicrophone() { MainActivity.this.toggleMicrophone(); }
            public void togglePrivacy(){if(ready&&session!=null)session.togglePrivacy();}
            public void key(int code){if(video==null||!video.isViewOnly())sendKeyChord(code);}
            public void keyHold(int code,boolean down){if(ready&&session!=null&&(video==null||!video.isViewOnly()))session.key(code,down);}
            public boolean textEdit(int count,String value){return (video==null||!video.isViewOnly())&&sendTextEdit(count,value);}
            public boolean pasteText(String text){return !isViewOnly()&&MainActivity.this.pasteText(text);}
            public void chord(int code,int[] modifiers){if(ready&&session!=null&&(video==null||!video.isViewOnly()))sendKeyChord(code,modifiers);}
            public void lockWorkstation(){if(ready&&session!=null)session.lockWorkstation(hostPlatform);}
            public void showDesktop(){
                if(!ready||session==null||(video!=null&&video.isViewOnly()))return;
                if("macos".equals(hostPlatform))session.chord(KeyCatalog.VK_F1+2,new int[]{KeyCatalog.VK_LWIN});
                else session.chord('D',new int[]{KeyCatalog.VK_LWIN});
            }
            public void showAllWindows(){
                if(!ready||session==null||(video!=null&&video.isViewOnly()))return;
                if("macos".equals(hostPlatform))session.chord(KeyCatalog.VK_UP,new int[]{KeyCatalog.VK_LCONTROL});
                else if("linux".equals(hostPlatform))sendKeyChord(KeyCatalog.VK_LWIN);
                else session.chord(KeyCatalog.VK_TAB,new int[]{KeyCatalog.VK_LWIN});
            }
            public void cycleOrientation(){
                remoteOrientation.cycleMode();
                if(controls!=null)controls.refreshOrientation();
                toast(L10n.tr("屏幕方向：")+remoteOrientation.modeLabel());
            }
            public String orientationLabel(){return remoteOrientation.modeLabel();}
            public boolean isOrientationLocked(){return remoteOrientation.mode()!=RemoteOrientation.MODE_AUTO;}
            public void toggleViewOnly(){
                if(video==null)return;
                boolean next=!video.isViewOnly();
                if(next){releaseKeys();if(keymapOverlay!=null)keymapOverlay.releaseAllInputs();}
                if(session!=null)session.setViewOnly(next);
                video.setViewOnly(next);
                syncKeyboardCapture();
                if(controls!=null)controls.setViewOnly(next);
                updateClipboardFocus();
                toast(L10n.tr(next?"已开启仅观看模式":"已退出仅观看模式"));
            }
            public boolean isViewOnly(){return video!=null&&video.isViewOnly();}
            public void setRelativeMouse(boolean relative){
                sessionDefaults.edit().putBoolean("relativeMouse",relative).apply();
                if(video!=null)video.setRelative(relative);
                if(controls!=null)controls.setRelative(relative);
            }
            public void onMousePreferencesChanged(){
                if(video!=null)video.reloadMousePreferences(preferences);
            }
            public void text(String value){if(video==null||!video.isViewOnly())sendText(value);}
            public void mute() {
                if (session == null) return;
                session.setMuted(!session.isMuted());
                sessionDefaults.edit().putBoolean(MUTED, session.isMuted()).apply();
                controls.setMuted(session.isMuted());
            }
            public void mouse(){boolean relative=!sessionDefaults.getBoolean("relativeMouse",true);setRelativeMouse(relative);}
            public boolean autoRotate() { return RemoteOrientation.enabled(sessionDefaults, preferences); }
            public void setAutoRotate(boolean enabled) {
                RemoteOrientation.setEnabled(MainActivity.this, sessionDefaults, enabled);
                remoteOrientation.setMode(enabled ? RemoteOrientation.MODE_AUTO : RemoteOrientation.MODE_LANDSCAPE);
                if (controls != null) controls.refreshOrientation();
            }
            public void displayResolution(RemoteDisplayResolutions.Mode mode){updateDisplayResolution(mode);}
            public void videoSettings(int field, int value) {
                if (field < 0 || field > 3) return;
                RemoteVideoSettings.Values old = MainActivity.this.videoSettings.selection;
                RemoteVideoSettings.Values requested = new RemoteVideoSettings.Values(
                        field == 0 ? value : old.quality, field == 1 ? value : old.frameRate,
                        field == 2 ? value : old.preference, field == 3 ? value : old.maxBitrateBps);
                int saveFields = field == 0 ? RemoteVideoSettings.SAVE_QUALITY
                        : field == 1 ? RemoteVideoSettings.SAVE_FRAME_RATE
                        : field == 3 ? RemoteVideoSettings.SAVE_MAX_BITRATE
                        : RemoteVideoSettings.SAVE_PREFERENCE;
                updateVideoSettings(requested, saveFields);
            }
            public void retryVideoSettings() {
                if (videoSettings.failed) updateVideoSettings(videoSettings.lastRequested, videoSettings.lastSaveFields);
            }
            public void setVideoFillScreen(boolean fill){if(video!=null)video.setFillScreen(fill);}
        });
        controls.setExpandedMouseVisibilityListener(expandedVisible->{if(video!=null)video.setForceCursorVisible(expandedVisible);});
        video.cursorPositionListener=(sx,sy,fromScreenTouch)->{if(controls!=null)controls.onCursorPositionChanged(sx-safeArea.getLeft()-safeArea.getPaddingLeft(),sy-safeArea.getTop()-safeArea.getPaddingTop(),fromScreenTouch);};
        controls.setHostPlatform(hostPlatform);controls.setRelative(sessionDefaults.getBoolean("relativeMouse",true));controls.setViewOnly(initialViewOnly);controls.setMuted(session.isMuted());controls.videoSettings(videoSettings);controls.displayResolutions(displayResolutions,selectedDisplay);root.addView(controls,new LinearLayout.LayoutParams(-1,-1));getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        controls.attachKeymapEditorHost(canvas);
        controls.attachGamePad(session,video,sessionDefaults);
        video.videoBottomChanged = controls::videoBottomChanged;
        controls.attachMouseBar(safeArea,safeArea.indexOfChild(root),new VirtualMouseBar(ui,video.mouseInput));
        syncKeymap.run();
        privacyChanged();
        video.remoteFocusChanged = () -> {
            physicalKeyboard.resetTextContext();
            if (controls != null) controls.resetKeyboardContext();
        };
        controls.requestApplyInsets();
        video.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
            if(controls!=null&&video!=null)controls.onCursorPositionChanged(video.cursorScreenX()-safeArea.getLeft()-safeArea.getPaddingLeft(),video.cursorScreenY()-safeArea.getTop()-safeArea.getPaddingTop(),false);
            if(!pictureInPictureUi&&!isInPictureInPictureMode())updatePictureInPicture();
        });
        pictureInPicture.connected();updatePictureInPicture();
        updateClipboardFocus();
        syncKeyboardCapture();
    }
    private void confirmDisconnect() {
        if (!ready || session == null || disconnectDialog != null) return;
        session.disconnectLockFailed = false;
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("断开远程连接？"));
        LinearLayout body = ui.column();
        disconnectMessage = ui.text("", 14, false);
        disconnectMessage.setTextColor(SessionControls.GLASS_TEXT_SECONDARY);
        disconnectMessage.setLineSpacing(dp(3), 1f);
        disconnectMessage.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(disconnectMessage);
        lockAction = ui.glassButton(L10n.tr("锁屏并断开"), SessionControls.GLASS_ACCENT,
                SessionControls.GLASS_ACCENT_SOFT, SessionControls.GLASS_ACCENT_STROKE,
                () -> session.requestDisconnectLock());
        LinearLayout.LayoutParams lockLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        lockLp.topMargin = dp(12);
        body.addView(lockAction, lockLp);
        dialog.add(body);
        cancelDisconnect = ui.glassButton(L10n.tr("取消"), SessionControls.GLASS_TEXT_PRIMARY,
                SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE, () -> {
                    if (disconnectDialog != null) disconnectDialog.dismiss();
                });
        disconnectAction = ui.glassButton(L10n.tr("断开连接"), Color.WHITE,
                SessionControls.GLASS_RED, Color.TRANSPARENT, () -> end(""));
        dialog.footerRow(cancelDisconnect, disconnectAction);
        dialog.setOnDismiss(() -> {
            disconnectDialog = null;
            disconnectMessage = lockAction = disconnectAction = cancelDisconnect = null;
        });
        disconnectDialog = dialog;
        disconnectLockChanged();
        disconnectDialog.show();
    }
    @Override public void disconnectLockChanged() {
        if (disconnectDialog == null) {
            // 抽屉的深色玻璃确认框发起「锁屏并断开」时，失败需要立刻反馈。
            if (session != null && session.disconnectLockFailed) {
                session.disconnectLockFailed = false;
                toast(L10n.tr("锁屏未成功，请手动锁屏后再断开连接。"));
            }
            return;
        }
        if (session == null) return;
        boolean pending = session.lockPending();
        boolean manual = Boolean.FALSE.equals(session.lockOnDisconnect) && !session.isViewOnly();
        disconnectMessage.setText(pending ? L10n.tr("正在请求锁屏…")
                : session.disconnectLockFailed ? L10n.tr("锁屏未成功，请手动锁屏后再断开连接。")
                : Boolean.TRUE.equals(session.lockOnDisconnect) ? L10n.tr("所有控制端断开后锁屏")
                : manual && session.otherControllersConnected ? L10n.tr("其他控制端正在使用此设备")
                : L10n.tr("断开后将返回首页"));
        lockAction.setVisibility(manual ? View.VISIBLE : View.GONE);
        lockAction.setEnabled(!pending && !session.otherControllersConnected);
        lockAction.setAlpha(lockAction.isEnabled() ? 1f : .45f);
        disconnectAction.setEnabled(!pending);
        cancelDisconnect.setEnabled(!pending);
        disconnectAction.setAlpha(pending ? .45f : 1f);
        cancelDisconnect.setAlpha(pending ? .45f : 1f);
        disconnectDialog.setCancelable(!pending);
    }
    private void end(String reason){
        clearLanFallback();
        if (disconnectDialog != null) disconnectDialog.dismiss();
        releaseKeys();
        clearKeymapVaultRequests();
        dismissWindowsUnlock();
        dismissPrivacyUnlockDialog();
        if (clipboardDialog != null) clipboardDialog.dismiss();
        if(backgroundSession!=null){BackgroundSession retained=backgroundSession;backgroundSession=null;retained.detach(this);retained.finish(reason);}
        boolean closeWindow=isInPictureInPictureMode();
        pictureInPicture.disconnect();updatePictureInPicture();
        if(keymapOverlay!=null)keymapOverlay.releaseAllInputs();
        if(controls!=null)controls.releaseTransientInputs();if(video!=null)video.releaseMouse();
        mainHandler.removeCallbacks(documentTimeout);documentSession=null;documentToSave=null;remoteServiceAvailable=false;
        resetRemoteVersionCheck();
        sessionDefaults = preferences;
        resetVideoSettings();
        previewCapture=null;previewCopying=false;
        if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}
        if(session!=null){session.close();session=null;}
        if(!foreground)stopSignaling();
        pendingPassword="";remoteClipboard="";hostPlatform="";displays=new JSONArray();ready=false;video=null;keymapOverlay=null;controls=null;getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(closeWindow){finish();return;}
        if(themeChanged()&&!isFinishing()){
            pendingConnectionMessage=reason;
            recreateForTheme();
            return;
        }
        home(reason);
        if(foreground&&hasNetworkConsent()&&lanDiscovery!=null)lanDiscovery.start();
        appUpdates.checkNow();
    }
    private SharedPreferences defaultsForDevice(String id) {
        SharedPreferences profile = history.deviceProfile(serverKey(), id);
        return profile.getBoolean("enabled", false) ? profile : preferences;
    }

    private void showProfileSelector(LinearLayout content, JSONObject device) {
        JSONArray recent = history.list(serverKey());
        if (recent.length() == 0) return;
        LinearLayout section = section(content, L10n.tr("会话设置"), MobileUi.SETTINGS_CARD_RADIUS);
        String global = L10n.tr("全局默认设置");
        String label = device == null ? global : RecentConnections.displayName(device);
        link(section, label, "", () -> {
            List<String> labels = new ArrayList<>();
            List<JSONObject> devices = new ArrayList<>();
            labels.add(global);
            devices.add(null);
            for (int index = 0; index < recent.length(); index++) {
                JSONObject item = recent.optJSONObject(index);
                if (item == null || item.optString("id").isEmpty()) continue;
                String id = item.optString("id"), name = RecentConnections.displayName(item);
                labels.add(name.equals(id) ? id : name + " · " + id);
                devices.add(item);
            }
            new AlertDialog.Builder(this).setTitle(L10n.tr("会话设置"))
                    .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                        if (index == 0) settings(); else deviceSettings(devices.get(index));
                    }).show();
        });
    }

    private void deviceSettings(JSONObject device) {
        LinearLayout content = formPage("device-settings", L10n.tr("会话设置"), this::settings);
        showProfileSelector(content, device);
        settingsDeviceId = device.optString("id");
        SharedPreferences profile = history.deviceProfile(serverKey(), settingsDeviceId);
        ui.gap(content, 12);
        Switch custom = new Switch(this);
        custom.setText(L10n.tr("使用设备专属设置"));
        ui.styleSwitch(custom);
        custom.setPadding(dp(16), dp(4), dp(16), dp(4));
        custom.setChecked(profile.getBoolean("enabled", false));
        section(content, "", MobileUi.SETTINGS_CARD_RADIUS).addView(custom, ui.size(-1, -2));
        if (custom.isChecked()) sessionSettings(content, profile);
        custom.setOnCheckedChangeListener((button, enabled) -> {
            SharedPreferences.Editor edit = profile.edit().clear();
            if (enabled) {
                edit.putBoolean("enabled", true);
                RemoteOrientation.copyDefaults(preferences, edit);
                SessionControls.copyOrbPlacement(this, edit);
                for (String key : new String[]{"relativeMouse", VirtualMousePreference.KEY, VirtualMousePreference.FIXED_POINTER_KEY,
                        VirtualMousePreference.GAME_KEY, VirtualMousePreference.FOLLOW_POINTER_KEY, VirtualMousePreference.INVERT_WHEEL_KEY,
                        AUTO_CAPTURE_MOUSE, SessionControls.SWAP_MAC_CTRL_CMD_KEY, SessionControls.AUTO_KEYBOARD,
                        "gameMode", "nativeTouch", FIXED_PICTURE, MUTED, CLIPBOARD_SYNC}) {
                    if (preferences.contains(key)) edit.putBoolean(key, preferences.getBoolean(key, false));
                }
                for (String key : new String[]{"videoPreference", RemoteVideoSettings.DEFAULT_QUALITY,
                        RemoteVideoSettings.DEFAULT_FRAME_RATE, RemoteVideoSettings.DEFAULT_MAX_BITRATE}) {
                    if (preferences.contains(key)) edit.putInt(key, preferences.getInt(key, 0));
                }
            }
            edit.apply();
            deviceSettings(device);
        });
    }

    private Switch addModeSwitch(LinearLayout parent, String label, boolean checked) {
        Switch toggle = new Switch(this);
        toggle.setText(label);
        ui.styleSwitch(toggle);
        toggle.setChecked(checked);
        toggle.setPadding(dp(16), dp(4), dp(16), dp(4));
        parent.addView(toggle, ui.size(-1, -2));
        return toggle;
    }

    private void addModeSwitch(LinearLayout parent, String label, SharedPreferences defaults, String key, boolean defaultValue) {
        addModeSwitch(parent, label, defaults.getBoolean(key, defaultValue))
                .setOnCheckedChangeListener((button, checked) -> defaults.edit().putBoolean(key, checked).apply());
    }

    private void sessionSettings(LinearLayout content, SharedPreferences defaults) {
        VirtualMousePreference virtualMousePreference = new VirtualMousePreference(defaults);
        LinearLayout mouse=section(content,L10n.tr("鼠标控制"),MobileUi.SETTINGS_CARD_RADIUS);boolean relative=defaults.getBoolean("relativeMouse",true);
        LinearLayout mousePickerWrap=column();mousePickerWrap.setPadding(dp(16),dp(14),dp(16),dp(12));
        mousePickerWrap.addView(text(L10n.tr("控制模式"),14,false));
        ui.gap(mousePickerWrap,8);
        mousePickerWrap.addView(segments(new String[]{L10n.tr("相对位置"),L10n.tr("绝对位置")},relative?0:1,true,index->defaults.edit().putBoolean("relativeMouse",index==0).apply()));
        ui.gap(mousePickerWrap,8);
        TextView mouseHint = text(L10n.tr("单指轻点左击，滑动移动光标，长按后拖动。双指轻点右击，滑动滚动，捏合缩放。放大后三指平移画面。"), 12, false);
        mouseHint.setTextColor(ui.secondary);
        mouseHint.setLineSpacing(dp(2), 1);
        mousePickerWrap.addView(mouseHint);
        mouse.addView(mousePickerWrap);
        ui.divider(mouse);
        LinearLayout vmWrap=column();vmWrap.setPadding(dp(16),dp(12),dp(16),dp(12));
        vmWrap.addView(text(L10n.tr("虚拟鼠标"),14,false));
        ui.gap(vmWrap,8);
        vmWrap.addView(segments(new String[]{L10n.tr("显示"),L10n.tr("隐藏")},PointerBallistics.loadVirtualMouseVisible(defaults, relative)?0:1,true,
                index->{boolean vis = index==0; PointerBallistics.saveVirtualMouseVisible(defaults, relative, vis); virtualMousePreference.setVisible(vis);}));
        mouse.addView(vmWrap);
        ui.divider(mouse);
        Mode mode = virtualMousePreference.mode();
        Switch pin = addModeSwitch(mouse, L10n.tr("固定虚拟鼠标指针"), mode == Mode.PINNED);
        ui.divider(mouse);
        Switch follow = addModeSwitch(mouse, L10n.tr("虚拟鼠标按键跟随指针"), mode == Mode.FOLLOW);
        CompoundButton.OnCheckedChangeListener changeMode = (button, checked) -> {
            Switch other = button == pin ? follow : pin;
            if (!checked && other.isChecked()) return;
            if (checked) other.setChecked(false);
            Mode next = !checked ? Mode.MANUAL : button == pin ? Mode.PINNED : Mode.FOLLOW;
            virtualMousePreference.setMode(next);
            if (defaults == preferences && video != null) {
                video.setFixedMousePointer(next == Mode.PINNED);
            }
        };
        pin.setOnCheckedChangeListener(changeMode);
        follow.setOnCheckedChangeListener(changeMode);
        if (defaults == preferences) {
            ui.divider(mouse);
            LinearLayout speedWrap=column();speedWrap.setPadding(dp(16),dp(12),dp(16),dp(10));
            LinearLayout speedTop=row();
            speedTop.addView(text(L10n.tr("指针速度"),15,false),new LinearLayout.LayoutParams(0,-2,1));
            int defaultSpeedPct=PointerBallistics.sensitivityPercent(PointerBallistics.DEFAULT_SENSITIVITY);
            float initSens=PointerBallistics.loadSensitivity(preferences);
            TextView speedValue=text(PointerBallistics.sensitivityPercent(initSens)+"%",14,true);
            speedValue.setTextColor(ui.blue);ui.tabular(speedValue);
            speedTop.addView(speedValue);
            TextView resetSpeed=text(L10n.tr("重置"),13,true);resetSpeed.setTextColor(ui.secondary);resetSpeed.setPadding(dp(12),dp(6),dp(4),dp(6));
            speedTop.addView(resetSpeed);
            speedWrap.addView(speedTop);
            SeekBar speedSeek=new SeekBar(this);speedSeek.setMax(PointerBallistics.SLIDER_MAX_PROGRESS);
            speedSeek.setProgress(Math.max(0,Math.min(PointerBallistics.SLIDER_MAX_PROGRESS,Math.round((PointerBallistics.sensitivityPercent(initSens)-PointerBallistics.SLIDER_MIN_PCT)/(float)PointerBallistics.SLIDER_STEP_PCT))));
            speedSeek.setProgressTintList(ColorStateList.valueOf(ui.blue));speedSeek.setThumbTintList(ColorStateList.valueOf(ui.blue));
            speedSeek.setContentDescription(L10n.tr("指针速度"));
            Runnable syncSpeedReset=()->{int pct=PointerBallistics.SLIDER_MIN_PCT+speedSeek.getProgress()*PointerBallistics.SLIDER_STEP_PCT;boolean diff=pct!=defaultSpeedPct;resetSpeed.setEnabled(diff);resetSpeed.setAlpha(diff?1f:.65f);resetSpeed.setTextColor(diff?ui.blue:ui.secondary);};
            syncSpeedReset.run();
            speedSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar s,int p,boolean fromUser){int pct=PointerBallistics.SLIDER_MIN_PCT+p*PointerBallistics.SLIDER_STEP_PCT;speedValue.setText(pct+"%");syncSpeedReset.run();if(fromUser)PointerBallistics.saveSensitivity(preferences,pct/100f);}
                public void onStartTrackingTouch(SeekBar s){}public void onStopTrackingTouch(SeekBar s){}
            });
            resetSpeed.setClickable(true);resetSpeed.setFocusable(true);
            MobileUi.applyPressFeedback(resetSpeed);
            resetSpeed.setOnClickListener(v->{speedSeek.setProgress(PointerBallistics.SLIDER_DEFAULT_PROGRESS);PointerBallistics.saveSensitivity(preferences,PointerBallistics.DEFAULT_SENSITIVITY);});
            speedWrap.addView(speedSeek,new LinearLayout.LayoutParams(-1,-2));
            mouse.addView(speedWrap);
            ui.divider(mouse);
            LinearLayout accelRow=row();accelRow.setPadding(dp(16),dp(4),dp(16),dp(4));accelRow.addView(text(L10n.tr("指针动态加速"),15,false),new LinearLayout.LayoutParams(0,-2,1));
            Switch accelSwitch=new Switch(this);ui.styleSwitch(accelSwitch);accelSwitch.setContentDescription(L10n.tr("指针动态加速"));accelSwitch.setChecked(PointerBallistics.loadAcceleration(preferences));
            accelSwitch.setOnCheckedChangeListener((b,checked)->PointerBallistics.saveAcceleration(preferences,checked));accelRow.addView(accelSwitch);mouse.addView(accelRow);
            ui.divider(mouse);
            LinearLayout naturalRow=row();naturalRow.setPadding(dp(16),dp(4),dp(16),dp(4));naturalRow.addView(text(L10n.tr("双指滚轮反向（自然滚动）"),15,false),new LinearLayout.LayoutParams(0,-2,1));
            Switch naturalSwitch=new Switch(this);ui.styleSwitch(naturalSwitch);naturalSwitch.setContentDescription(L10n.tr("双指滚轮反向（自然滚动）"));naturalSwitch.setChecked(PointerBallistics.loadNaturalScroll(preferences));
            naturalSwitch.setOnCheckedChangeListener((b,checked)->PointerBallistics.saveNaturalScroll(preferences,checked));naturalRow.addView(naturalSwitch);mouse.addView(naturalRow);
        }
        ui.divider(mouse);
        addModeSwitch(mouse, L10n.tr("翻转滚轮方向"), defaults, VirtualMousePreference.INVERT_WHEEL_KEY, false);
        ui.divider(mouse);
        addModeSwitch(mouse, L10n.tr("游戏模式"), defaults, "gameMode", false);
        ui.divider(mouse);
        addModeSwitch(mouse, L10n.tr("原生触控"), defaults, "nativeTouch", false);
        ui.divider(mouse);
        addModeSwitch(mouse, L10n.tr("全屏时自动捕获外接鼠标"), defaults, AUTO_CAPTURE_MOUSE, false);
        TextView captureHint = text(L10n.tr("捕获后更容易点击桌面边缘，但鼠标速度可能改变。按 Ctrl+Alt+Enter 可切换捕获。"), 12, false);
        captureHint.setTextColor(ui.secondary);
        captureHint.setLineSpacing(dp(2), 1);
        captureHint.setPadding(dp(16), dp(4), dp(16), dp(12));
        mouse.addView(captureHint);
        LinearLayout keyboardSection = section(content, L10n.tr("键盘"), MobileUi.SETTINGS_CARD_RADIUS);
        addModeSwitch(keyboardSection, L10n.tr("点击输入框自动弹出键盘"), defaults, SessionControls.AUTO_KEYBOARD, false);
        LinearLayout clipboardSection = section(content, L10n.tr("剪贴板"), MobileUi.SETTINGS_CARD_RADIUS);
        clipboardSection.setPadding(dp(12), dp(12), dp(12), dp(12));
        Switch clipboardSync = clipboardSwitch(clipboardSection, defaults.getBoolean(CLIPBOARD_SYNC, true));
        clipboardSync.setOnCheckedChangeListener((button, checked) -> defaults.edit().putBoolean(CLIPBOARD_SYNC, checked).apply());
        LinearLayout panning = section(content, L10n.tr("光标贴边时画面行为"), MobileUi.SETTINGS_CARD_RADIUS,
                L10n.tr("放大后可用三指拖动画面。"));
        panning.setPadding(dp(16), dp(12), dp(16), dp(12));
        SegmentedControl edgeMode = segments(new String[]{L10n.tr("自动平移"), L10n.tr("保持原位")},
                defaults.getBoolean(FIXED_PICTURE, false) ? 1 : 0, true,
                index -> defaults.edit().putBoolean(FIXED_PICTURE, index == 1).apply());
        edgeMode.enableSliding();
        panning.addView(edgeMode);
        LinearLayout picture = section(content, L10n.tr("画面偏好"), MobileUi.SETTINGS_CARD_RADIUS);
        picture.setPadding(dp(16), dp(14), dp(16), dp(14));
        RemoteVideoSettings videoDefaults = loadVideoDefaults(defaults);
        picture.addView(text(L10n.tr("偏好模式"), 14, false));
        ui.gap(picture, 8);
        picture.addView(segments(RemoteVideoSettings.preferences(), videoDefaults.selection.preference, true,
                index -> defaults.edit().putInt("videoPreference", index).apply()));
        ui.gap(picture, 14);
        picture.addView(text(L10n.tr("画面质量"), 14, false));
        ui.gap(picture, 8);
        String[] qualities = {L10n.tr("低"), L10n.tr("中"), L10n.tr("高")};
        int recommended = videoDefaults.recommendedQuality;
        SegmentedControl qualityPicker = segments(qualities, videoDefaults.selection.quality, true,
                index -> defaults.edit().putInt(RemoteVideoSettings.DEFAULT_QUALITY, index).apply());
        picture.addView(qualityPicker);
        ui.gap(picture, 6);
        TextView recommendedHint = text(L10n.format("当前推荐：{0}", qualities[recommended]), 12, false);
        recommendedHint.setTextColor(ui.secondary);
        picture.addView(recommendedHint);
        ui.gap(picture, 14);
        List<Integer> rates = Arrays.asList(30, 60, 90, 120, 144, 165, 180, 240);
        int currentRate = videoDefaults.selection.frameRate;
        LinearLayout fpsHeader = row();
        fpsHeader.addView(text(L10n.tr("画面采集帧率"), 14, false), new LinearLayout.LayoutParams(0, -2, 1));
        TextView fpsValue = text(rates.contains(currentRate) ? currentRate + " fps"
                : L10n.format("{0} fps · 自定义", currentRate), 12, true);
        fpsValue.setTextColor(rates.contains(currentRate) ? ui.secondary : ui.blue);
        ui.tabular(fpsValue);
        fpsHeader.addView(fpsValue);
        picture.addView(fpsHeader);
        ui.gap(picture, 8);
        HorizontalScrollView fpsScroll = new HorizontalScrollView(this);
        fpsScroll.setHorizontalScrollBarEnabled(false);
        fpsScroll.setFillViewport(true);
        LinearLayout fpsBar = row();
        fpsBar.setPadding(dp(MobileUi.SEGMENT_INSET), dp(MobileUi.SEGMENT_INSET),
                dp(MobileUi.SEGMENT_INSET), dp(MobileUi.SEGMENT_INSET));
        fpsScroll.setBackground(ui.background(ui.control, 12));
        TextView[] fpsButtons = new TextView[rates.size()];
        int[] selectedFpsIdx = {rates.indexOf(currentRate)};
        Runnable styleFps = () -> {
            for (int i = 0; i < fpsButtons.length; i++) {
                boolean active = i == selectedFpsIdx[0];
                fpsButtons[i].setTextColor(active ? (ui.dark ? Color.WHITE : ui.ink) : ui.secondary);
                fpsButtons[i].setTypeface(Typeface.create("sans-serif-medium", active ? Typeface.BOLD : Typeface.NORMAL));
                fpsButtons[i].setBackground(active ? ui.pillBackground(ui.selection, ui.dark ? 0x1AFFFFFF : 0x0F000000, 9) : null);
            }
        };
        for (int i = 0; i < rates.size(); i++) {
            final int idx = i;
            final int rate = rates.get(i);
            TextView btn = ui.action(String.valueOf(rate), ui.ink, () -> {
                selectedFpsIdx[0] = idx;
                fpsValue.setText(rate + " fps");
                fpsValue.setTextColor(ui.secondary);
                styleFps.run();
                defaults.edit().putInt(RemoteVideoSettings.DEFAULT_FRAME_RATE, rate).apply();
            });
            btn.setTextSize(13);
            btn.setMinHeight(0);
            btn.setMinWidth(dp(44));
            btn.setPadding(dp(10), 0, dp(10), 0);
            btn.setSingleLine(true);
            ui.tabular(btn);
            fpsButtons[i] = btn;
            fpsBar.addView(btn, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(MobileUi.SEGMENT_HEIGHT - MobileUi.SEGMENT_INSET * 2)));
        }
        styleFps.run();
        fpsScroll.addView(fpsBar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        if (selectedFpsIdx[0] >= 0) {
            final TextView activeView = fpsButtons[selectedFpsIdx[0]];
            fpsScroll.post(() -> {
                int target = activeView.getLeft() - (fpsScroll.getWidth() - activeView.getWidth()) / 2;
                fpsScroll.scrollTo(Math.max(0, target), 0);
            });
        }
        picture.addView(fpsScroll);
        ui.gap(content, 12);
        LinearLayout direction = section(content, L10n.tr("屏幕方向"), MobileUi.SETTINGS_CARD_RADIUS);
        Switch autoRotate = new Switch(this);
        autoRotate.setText(L10n.tr("自动旋转屏幕"));
        ui.styleSwitch(autoRotate);
        autoRotate.setPadding(dp(16), dp(4), dp(16), dp(4));
        autoRotate.setTooltipText(L10n.tr("手机全屏会话中，开启后画面随手机旋转，不受系统方向锁定影响。关闭后锁定当前方向。"));
        autoRotate.setChecked(RemoteOrientation.enabled(defaults, preferences));
        autoRotate.setOnCheckedChangeListener((button, checked) ->
                RemoteOrientation.setEnabled(this, defaults, checked));
        direction.addView(autoRotate, ui.size(-1, -2));
        ui.gap(content, 16);
    }

    private void settings(){ settings(false); }
    private void settings(boolean serverExpanded){
        LinearLayout content=formPage("settings",L10n.tr("设置"),()->home(""));
        LinearLayout appearance=section(content,L10n.tr("主题模式"),MobileUi.SETTINGS_CARD_RADIUS);
        appearance.setPadding(dp(12),dp(10),dp(12),dp(10));
        appearance.addView(segments(ThemeMode.labels(),themeMode.ordinal(),true,index->{
            themeMode=ThemeMode.CHOICES[index];
            ThemeMode.save(preferences,themeMode);
            ThemeMode.applyToSystem(this,themeMode);
            if(themeChanged())recreateForTheme();
        }));
        ui.gap(content,8);
        showProfileSelector(content, null);
        sessionSettings(content, preferences);
        LinearLayout background = section(content, "", MobileUi.SETTINGS_CARD_RADIUS);
        if (Build.VERSION.SDK_INT >= 30) {
            preferenceSwitch(background, L10n.tr("使用摄像头挖孔区域"), EDGE_VIDEO, false, checked -> {});
            ui.divider(background);
        }
        preferenceSwitch(background, L10n.tr("切换应用时进入画中画"), AUTO_PICTURE_IN_PICTURE, true,
                checked -> updatePictureInPicture());
        ui.gap(content, 12);
        LinearLayout hardwareKeys = section(content, L10n.tr("实体按键替代"), MobileUi.SETTINGS_CARD_RADIUS);
        preferenceSwitch(hardwareKeys, L10n.tr("右 Ctrl → 远端 Win"), RIGHT_CTRL_AS_WIN, false, physicalKeyboard::setRightCtrlAsWin);
        ui.divider(hardwareKeys);
        preferenceSwitch(hardwareKeys, L10n.tr("Alt+Caps Lock → 远端 Alt+Tab"), ALT_CAPS_AS_ALT_TAB, false, physicalKeyboard::setAltCapsAsAltTab);
        ui.divider(hardwareKeys);
        preferenceSwitch(hardwareKeys, L10n.tr("鼠标返回键 → 远端右键"), MOUSE_BACK_AS_RIGHT_CLICK, false,
                checked -> mouseBackAsRightClick = checked);
        footer(content, L10n.tr("仅在前台远控时替代应用收到的实体按键，不拦截系统保留键。本机 Caps Lock 状态仍可能改变。"));
        ui.gap(content, 8);
        LinearLayout relay = section(content, "", MobileUi.SETTINGS_CARD_RADIUS);
        preferenceSwitch(relay, L10n.tr("强制中继连接"), NativeSession.FORCE_RELAY_PREFERENCE, false, checked -> {});
        ui.gap(content, 12);
        serverSettings(content, serverExpanded);
        identitySummary=text("",12,false);identitySummary.setTextColor(ui.secondary);ui.tabular(identitySummary);identitySummary.setGravity(Gravity.CENTER);identitySummary.setPadding(dp(16),dp(12),dp(16),0);identitySummary.setTextIsSelectable(true);content.addView(identitySummary);renderSignaling();
        TextView accessHint = text(L10n.tr("本设备仅作为控制端使用，无访问密码"), 12, false);
        accessHint.setTextColor(ui.secondary);
        accessHint.setGravity(Gravity.CENTER);
        accessHint.setPadding(dp(16), dp(4), dp(16), dp(12));
        content.addView(accessHint);
        LinearLayout trust=section(content,L10n.tr("本机配对信息"),MobileUi.SETTINGS_CARD_RADIUS);
        link(trust,L10n.tr("查看指纹"),"",this::showPairingInfo);ui.gap(content,12);
        LinearLayout privacy=section(content,L10n.tr("隐私"),MobileUi.SETTINGS_CARD_RADIUS);link(privacy,L10n.tr("隐私与授权"),preferences.getBoolean("networkConsent",false)?L10n.tr("已授权"):L10n.tr("未授权"),this::privacyPage);ui.divider(privacy);
        LinearLayout preview=row();preview.setPadding(dp(16),dp(4),dp(16),dp(4));preview.addView(text(L10n.tr("保存远程画面预览"),15,false),new LinearLayout.LayoutParams(0,-2,1));previewSwitch=new Switch(this);ui.styleSwitch(previewSwitch);previewSwitch.setContentDescription(L10n.tr("保存远程画面预览"));preview.addView(previewSwitch);privacy.addView(preview);
        previewSwitch.setOnCheckedChangeListener((button,checked)->{if(updatingPreviewSwitch)return;if(checked){renderPreviews();confirmPreviewSaving();}else previews.setEnabled(false);});
        ui.divider(privacy);clearPreviewsButton=ui.action(L10n.tr("清除预览图"),ui.red,this::confirmClearPreviews);clearPreviewsButton.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);clearPreviewsButton.setTypeface(Typeface.DEFAULT);clearPreviewsButton.setPadding(dp(16),0,dp(16),0);privacy.addView(clearPreviewsButton,ui.size(-1,48));
        previewCleanupError=text("",12,false);previewCleanupError.setTextColor(ui.red);previewCleanupError.setPadding(dp(16),dp(8),dp(16),dp(12));privacy.addView(previewCleanupError);renderPreviews();
        ui.gap(content,16);LinearLayout about=section(content,"",MobileUi.SETTINGS_CARD_RADIUS);LinearLayout aboutLink=link(about,L10n.tr("关于"),L10n.tr("新版本"),this::about);aboutUpdateRow=aboutLink;
        aboutUpdateLabel=(TextView)aboutLink.getChildAt(1);aboutUpdateLabel.setPadding(0,0,dp(8),0);
        aboutUpdateDot=updateDot();LinearLayout.LayoutParams dotPosition=new LinearLayout.LayoutParams(dp(8),dp(8));dotPosition.setMarginEnd(dp(8));aboutLink.addView(aboutUpdateDot,2,dotPosition);renderAppUpdates();
    }
    private EditText serverField(LinearLayout parent, int id, String title, String hint, int inputType) {
        TextView label = text(title, 14, false);
        parent.addView(label);
        ui.gap(parent, 6);
        EditText input = field(hint, inputType);
        input.setId(id);
        label.setLabelFor(input.getId());
        input.setContentDescription(title);
        input.setPaddingRelative(dp(14), dp(8), dp(14), dp(8));
        input.setMinHeight(dp(48));
        parent.addView(input, ui.size(-1, -2));
        return input;
    }

    private void serverSettings(LinearLayout content, boolean expanded) {
        boolean custom = !host.equals("api.crossdesk.cn") || port != 9099;
        LinearLayout card = section(content, "", MobileUi.SETTINGS_CARD_RADIUS);
        String title = L10n.tr("服务器");
        LinearLayout header = linkRow(card, title, custom ? L10n.tr("自定义") : L10n.tr("默认"));
        TextView detail = (TextView) header.getChildAt(1);
        View arrow = header.getChildAt(2);

        LinearLayout fields = column();
        fields.setId(R.id.server_fields);
        fields.setVisibility(expanded ? View.VISIBLE : View.GONE);
        arrow.setRotation(expanded ? 90 : 0);
        card.addView(fields);
        ui.divider(fields);
        LinearLayout form = column();
        form.setPaddingRelative(dp(16), dp(4), dp(16), dp(14));
        fields.addView(form);
        Switch toggle = new Switch(this);
        toggle.setId(R.id.custom_server);
        toggle.setText(L10n.tr("使用自定义服务器"));
        ui.styleSwitch(toggle);
        toggle.setChecked(custom);
        form.addView(toggle, ui.size(-1, -2));

        LinearLayout endpoint = column();
        form.addView(endpoint);
        int addressType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI;
        EditText address = serverField(endpoint, R.id.server_address, L10n.tr("服务器地址"), "server.example.com", addressType);
        address.setText(custom ? host : "");
        ui.gap(endpoint, 12);
        EditText number = serverField(endpoint, R.id.server_port, L10n.tr("服务器端口"), "9099", InputType.TYPE_CLASS_NUMBER);
        ui.tabular(number);
        number.setText(custom ? String.valueOf(port) : "");
        ui.gap(endpoint, 12);
        endpoint.setVisibility(custom ? View.VISIBLE : View.GONE);
        toggle.setOnCheckedChangeListener((button, checked) -> {
            endpoint.setVisibility(checked ? View.VISIBLE : View.GONE);
            String value = checked ? L10n.tr("自定义") : L10n.tr("默认");
            detail.setText(value);
            header.setContentDescription(title + "，" + value);
        });

        EditText proxy = serverField(form, R.id.network_proxy, L10n.tr("网络代理"), "proxy:8080", addressType);
        proxy.setText(preferences.getString(NativeSession.PROXY_PREFERENCE, ""));
        ui.gap(form, 6);
        TextView hint = text(L10n.tr("留空时直接连接。"), 12, false);
        hint.setTextColor(ui.secondary);
        form.addView(hint);

        Switch sessionProxy = new Switch(this);
        sessionProxy.setId(R.id.session_proxy);
        sessionProxy.setText(L10n.tr("远控数据也使用代理"));
        ui.styleSwitch(sessionProxy);
        sessionProxy.setChecked(preferences.getBoolean(NativeSession.SESSION_PROXY_PREFERENCE, false));
        form.addView(sessionProxy);
        Runnable saveAndCollapse = () -> {
            if (!saveNetworkSettings(toggle.isChecked(), address, number, proxy, sessionProxy.isChecked())) return;
            hideKeyboard();
            fields.setVisibility(View.GONE);
            arrow.animate().rotation(0).setDuration(MobileUi.PRESS_DURATION_MS).setInterpolator(MobileUi.easeOut()).start();
            boolean savedCustom = !host.equals("api.crossdesk.cn") || port != 9099;
            toggle.setChecked(savedCustom);
            address.setText(savedCustom ? host : "");
            number.setText(savedCustom ? String.valueOf(port) : "");
            proxy.setText(preferences.getString(NativeSession.PROXY_PREFERENCE, ""));
        };
        ui.divider(fields);
        fields.addView(ui.action(L10n.tr("完成"), ui.blue, saveAndCollapse));
        header.setOnClickListener(v -> {
            if (fields.getVisibility() == View.VISIBLE) saveAndCollapse.run();
            else {
                fields.setVisibility(View.VISIBLE);
                arrow.animate().rotation(90).setDuration(MobileUi.PRESS_DURATION_MS).setInterpolator(MobileUi.easeOut()).start();
            }
        });
        backAction = () -> {
            if (fields.getVisibility() != View.VISIBLE || saveNetworkSettings(toggle.isChecked(), address, number, proxy, sessionProxy.isChecked())) {
                hideKeyboard();
                home("");
            }
        };
    }
    private void preferenceSwitch(LinearLayout card, String label, String preference, boolean defaultValue,
                                  java.util.function.Consumer<Boolean> update) {
        LinearLayout item = row();
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(dp(16), dp(4), dp(16), dp(4));
        item.addView(text(label, 15, false), new LinearLayout.LayoutParams(0, -2, 1));
        Switch toggle = new Switch(this);
        ui.styleSwitch(toggle);
        toggle.setContentDescription(label);
        toggle.setChecked(preferences.getBoolean(preference, defaultValue));
        toggle.setOnCheckedChangeListener((button, checked) -> {
            preferences.edit().putBoolean(preference, checked).apply();
            update.accept(checked);
        });
        item.addView(toggle);
        card.addView(item);
    }
    private void showPairingInfo(){
        NativeSession.pairingInfo(this,localIdentity,info->{
            if(isFinishing()||isDestroyed()||!page.equals("settings"))return;
            if(info==null){toast(L10n.tr("安全存储不可用，请解锁设备后重试"));return;}
            TextView fingerprint=text(info.optString("fingerprint").replaceAll("(.{4})(?!$)","$1 "),14,false);
            fingerprint.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));ui.tabular(fingerprint);fingerprint.setLetterSpacing(0.04f);fingerprint.setTextIsSelectable(true);fingerprint.setPadding(dp(24),dp(16),dp(24),dp(16));
            new AlertDialog.Builder(this).setTitle(L10n.tr("本机配对信息"))
                .setMessage(L10n.tr("将配对信息添加到被控端的可信设备列表，并核对指纹。"))
                .setView(fingerprint).setNegativeButton(L10n.tr("取消"),null)
                .setPositiveButton(L10n.tr("复制配对信息"),(dialog,which)->{
                    try{((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("CrossDesk",info.getString("pairing")));toast(L10n.tr("配对信息已复制。"));}
                    catch(Exception error){toast(L10n.tr("无法复制配对信息，请重试。"));}
                }).show();
        });
    }
    private void confirmPreviewSaving(){
        previewDialog=new AlertDialog.Builder(this).setTitle(L10n.tr("保存远程画面预览？"))
            .setMessage(L10n.tr("预览可能包含远程电脑上的个人或工作信息。开启后，每次连接会自动将一张画面保存在本机并显示在最近连接中。你可以随时关闭并清除。"))
            .setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("开启保存"),(d,w)->previews.setEnabled(true)).show();
        previewDialog.setOnDismissListener(d->{previewDialog=null;renderPreviews();});
    }
    private void confirmClearPreviews(){
        previewDialog=new AlertDialog.Builder(this).setTitle(L10n.tr("清除预览图？"))
            .setMessage(L10n.tr("将删除本机保存的所有远程预览图，保留连接记录和密码。")+(previews.enabled()?L10n.tr("后续连接仍会保存新的预览图。"):""))
            .setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("清除"),(d,w)->previews.clear()).show();
        previewDialog.setOnDismissListener(d->previewDialog=null);
    }
    private void renderPreviews(){
        if(previews==null)return;
        if(!previews.enabled()||previews.cleaning)previewCapture=null;
        if(previewSwitch!=null){updatingPreviewSwitch=true;previewSwitch.setChecked(previews.enabled());previewSwitch.setEnabled(preferences.getBoolean("networkConsent",false)&&!previews.cleaning);updatingPreviewSwitch=false;}
        if(clearPreviewsButton!=null){clearPreviewsButton.setText(previews.cleaning?L10n.tr("正在清除…"):L10n.tr("清除预览图"));clearPreviewsButton.setEnabled(!previews.cleaning);}
        if(previewCleanupError!=null){previewCleanupError.setText(previews.cleanupError);previewCleanupError.setVisibility(previews.cleanupError.isEmpty()?View.GONE:View.VISIBLE);}
        for(Runnable card:previewCards)card.run();
    }
    private void capturePreviewIfNeeded(){
        if(!ready||video==null||previewCapture==null||previewCopying||!previews.current(previewCapture))return;
        if(!history.contains(serverKey(),connectedRemote)){previewCapture=null;return;}
        RemotePreviewStore.Capture capture=previewCapture;NativeSession source=session;previewCopying=true;
        video.capturePreview(bitmap->{
            if(session!=source||previewCapture!=capture||!previews.current(capture)){if(bitmap!=null)bitmap.recycle();return;}
            previewCopying=false;
            if(bitmap!=null){previewCapture=null;previews.save(capture,bitmap);}
            else if(++previewAttempts>=3)previewCapture=null;
        });
    }
    private SegmentedControl segments(String[] titles,int selected,boolean enabled,java.util.function.IntConsumer changed){
        return new SegmentedControl(ui,titles,selected,enabled,changed);
    }
    private boolean saveNetworkSettings(boolean custom, EditText address, EditText number, EditText proxy, boolean full) {
        String name = "api.crossdesk.cn";
        int value = 9099;
        if (custom) {
            name = address.getText().toString().trim();
            if (name.length() > 253 || !name.matches("[A-Za-z0-9.-]+") || name.startsWith(".") || name.endsWith(".")) {
                address.setError(L10n.tr("填写主机名或 IPv4 地址，不含协议和路径"));
                return false;
            }
            try { value = Integer.parseInt(number.getText().toString()); }
            catch (NumberFormatException e) { number.setError(L10n.tr("请输入 1–65535 范围内的端口")); return false; }
            if (value < 1 || value > 65535) { number.setError(L10n.tr("端口范围为 1–65535")); return false; }
        }
        String normalized = NativeSession.normalizeProxy(proxy.getText().toString(), full);
        if (normalized == null) {
            proxy.setError(L10n.tr("请检查代理地址和账号设置。"));
            return false;
        }
        host = name;
        port = value;
        preferences.edit().putString("host", host).putInt("port", port)
                .putString(NativeSession.PROXY_PREFERENCE, normalized)
                .putBoolean(NativeSession.SESSION_PROXY_PREFERENCE, full && !normalized.isEmpty()).apply();
        ensureSignaling();
        return true;
    }
    private void announcements(){
        installRoot("announcements",false);LinearLayout bar=navigation(L10n.tr("通知公告"),()->home(""));
        bar.removeViewAt(bar.getChildCount()-1);announcementRefresh=ui.iconButton("refresh",L10n.tr("刷新公告"),announcementInbox::refresh);bar.addView(announcementRefresh,ui.size(44,44));
        announcementView=new AnnouncementView(ui,announcementInbox,null,this::announcementDetail,this::connectAnnouncements);
        root.addView(announcementView,new LinearLayout.LayoutParams(-1,0,1));announcementInbox.refresh();renderAnnouncements();
    }
    private void announcementDetail(AnnouncementInbox.Item item){
        installRoot("announcement-detail",false);navigation(L10n.tr("公告详情"),this::announcements);
        announcementView=new AnnouncementView(ui,announcementInbox,item,this::announcementDetail,this::connectAnnouncements);
        root.addView(announcementView,new LinearLayout.LayoutParams(-1,0,1));announcementInbox.markRead(item);
    }
    private void connectAnnouncements(){
        if(!preferences.getBoolean("networkConsent",false))consent(()->{ensureSignaling();renderAnnouncements();});
        else{stopSignaling();ensureSignaling();}
    }
    private void renderAnnouncements(){
        if(announcementBadge!=null){int unread=announcementInbox.unread;announcementBadge.setText(unread>99?"99+":String.valueOf(unread));announcementBadge.setVisibility(unread>0?View.VISIBLE:View.GONE);
            if(android.os.Build.VERSION.SDK_INT>=30)((View)announcementBadge.getParent()).setStateDescription(unread>0?L10n.format("{0} 条未读",unread):L10n.tr("无未读公告"));}
        if(announcementRefresh!=null){boolean enabled=announcementInbox.isConnected()&&!announcementInbox.loading;announcementRefresh.setEnabled(enabled);announcementRefresh.setAlpha(enabled?1:.4f);}
        if(announcementView!=null)announcementView.render();
    }
    @Override public void announcement(JSONObject message){
        if(!preferences.getBoolean("networkConsent",false)||signalState!=1)return;
        if("announcements_changed".equals(message.optString("type")))announcementInbox.catalogChanged(message.optBoolean("reset_pages"));else announcementInbox.receive(message);
    }
    @Override public void announcementFailed(String requestId){announcementInbox.failed(requestId);}
    private void privacyPage(){
        LinearLayout content=formPage("privacy",L10n.tr("隐私与授权"),this::settings);LinearLayout card=section(content,"");boolean consent=preferences.getBoolean("networkConsent",false);link(card,L10n.tr("授权状态"),consent?L10n.tr("已授权"):L10n.tr("未授权"),()->{});ui.divider(card);link(card,L10n.tr("隐私政策"),"",this::privacyPolicyPage);
        footer(content,L10n.tr("设备身份及选择保存的访问密码使用 Android Keystore 加密。连接记录仅保存在本机，不纳入设备备份。会话结束时清除应用内缓存的远端剪贴板文本。离开应用后通过画中画或连接通知保持会话，可在应用或通知中断开。"));
        if(consent)content.addView(ui.action(L10n.tr("撤回联网授权"),ui.red,()->new AlertDialog.Builder(this).setTitle(L10n.tr("撤回联网授权？")).setMessage(L10n.tr("撤回后将停止远程连接、关闭画面预览保存并清除已有预览。连接记录和密码会保留，重新连接前需再次授权。")).setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("撤回"),(d,w)->{preferences.edit().putBoolean("networkConsent",false).apply();appUpdateInstaller.stop();appUpdates.setEnabled(false);previews.setEnabled(false);stopSignaling();announcementInbox.reset();privacyPage();}).show()));else content.addView(ui.primary(L10n.tr("阅读并授权"),()->consent(this::privacyPage)));
    }
    private void privacyPolicyPage(){
        installRoot("privacy-policy",false);navigation(L10n.tr("隐私政策"),this::privacyPage);
        ScrollView policyView=new PrivacyPolicyDocument(this).view(ui);ui.hideScrollbars(policyView);
        root.addView(policyView,new LinearLayout.LayoutParams(-1,0,1));
    }
    String applicationVersion(){
        try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(android.content.pm.PackageManager.NameNotFoundException error){return "";}
    }
    View updateDot(){return ui.statusDot(ui.statusRed,8);}
    boolean hasNetworkConsent(){return preferences.getBoolean("networkConsent",false);}
    void checkAppUpdates(){
        appUpdateInstaller.resetFailure();
        if(hasNetworkConsent())appUpdates.checkNow();
        else consent(appUpdates::checkNow);
    }
    void downloadAppUpdate(){
        if(foreground&&hasNetworkConsent())appUpdateInstaller.start(appUpdates.updatePackage);
    }
    private void renderAppUpdates(){
        boolean available=appUpdates.updateAvailable();
        if(settingsUpdateDot!=null)settingsUpdateDot.setVisibility(available?View.VISIBLE:View.GONE);
        if(aboutUpdateDot!=null)aboutUpdateDot.setVisibility(available?View.VISIBLE:View.GONE);
        if(aboutUpdateLabel!=null)aboutUpdateLabel.setVisibility(available?View.VISIBLE:View.GONE);
        if(settingsUpdateButton!=null)settingsUpdateButton.setContentDescription(available?L10n.tr("设置，有新版本"):L10n.tr("设置"));
        if(aboutUpdateRow!=null)aboutUpdateRow.setContentDescription(available?L10n.tr("关于，有新版本"):L10n.tr("关于"));
        if(aboutPages!=null&&page.equals("about"))aboutPages.renderUpdates();
    }
    private AboutPages aboutPages(){
        if(aboutPages==null)aboutPages=new AboutPages(this,ui,this::settings,appUpdates,appUpdateInstaller);
        return aboutPages;
    }
    private void about(){ aboutPages().show(); }
    private void sendText(String value){sendTextEdit(0,value);}
    private boolean sendTextEdit(int count,String value){
        if(session==null)return false;
        if(session.textEdit(count,value,hostPlatform))return true;
        toast(L10n.tr("当前远端不支持直接输入此文本，请使用支持文本输入的被控端版本，或通过剪贴板发送"));return false;
    }
    private boolean pasteText(String text) {
        if (!ready || session == null || (video != null && video.isViewOnly())) return false;
        if (text == null || text.isEmpty()) {
            toast(L10n.tr("剪贴板中没有文本"));
            return false;
        }
        if (text.indexOf('\0') >= 0) {
            toast(L10n.tr("指令发送失败，请重试"));
            return false;
        }
        if (text.length() > NativeSession.MAX_CLIPBOARD_BYTES) {
            toast(L10n.tr("文本超过 128 KB"));
            return false;
        }
        byte[] utf8 = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (utf8.length <= 16 * 1024) {
            if (session.textEdit(0, text, hostPlatform)) return true;
            toast(L10n.tr("当前远端不支持直接输入此文本，请使用支持文本输入的被控端版本，或通过剪贴板发送"));
            return false;
        }
        return session.pasteClipboardText(text, hostPlatform);
    }
    private void sendKeyChord(int code, int... modifiers) {
        if (!ready || session == null) return;
        // Capture ownership on the input thread before queuing the chord on RTC.
        int[] addedModifiers = Arrays.stream(RemoteShortcuts.normalize(modifiers))
                .filter(modifier -> !physicalKeyboard.isHeld(modifier)).toArray();
        session.chord(code, addedModifiers, !physicalKeyboard.isHeld(code));
    }
    private void shortcut(int code){sendKeyChord(code, hostPlatform.equals("macos") ? 0x5B : 0x11);}
    private void selectDisplay() {
        if (!ready || session == null || session.displayFixed) return;
        NativeSession current = session;
        JSONArray outputs = displays;
        java.util.List<Integer> slots = new java.util.ArrayList<>();
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (int i = 0; i < Math.min(outputs.length(), 32); ++i) {
            JSONObject output = outputs.optJSONObject(i);
            if (output == null) continue;
            if ("linux".equals(hostPlatform) && (output.optInt("right") <= output.optInt("left")
                    || output.optInt("bottom") <= output.optInt("top"))) continue;
            slots.add(i);
            labels.add((i + 1) + " · " + output.optString("name", L10n.tr("显示器")));
        }
        if (slots.isEmpty()) { toast(L10n.tr("等待远端屏幕信息")); return; }
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("显示器"));
        for (int i = 0; i < slots.size(); i++) {
            final int slot = slots.get(i);
            dialog.option(labels.get(i), slot == selectedDisplay, false, () -> {
                if (session != current || current.displayFixed || displays != outputs) return;
                current.control(4, slot);
                showDisplay(slot);
            });
        }
        dialog.buttons(L10n.tr("取消"), null, false, null).show();
    }
    private void showDisplay(int slot) {
        if (slot != selectedDisplay && video != null) video.resetViewport();
        if (session != null) session.cancelTextFocus();
        selectedDisplay = slot;
        if (controls != null) {
            controls.displayResolutions(displayResolutions, slot);
            controls.resetVideoStatistics();
        }
    }
    private void secureAttention(){
        if(!ready||session==null||!hostPlatform.equals("windows"))return;
        if(!remoteServiceAvailable){controlFeedback(L10n.tr("请在远端启用 CrossDesk 系统服务后重试"));return;}
        session.secureAttention();
    }
    private void chooseFile(){
        if(!ready||session==null)return;
        openDocument(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true),null);
    }
    private void saveReceivedFile(java.io.File file){
        if(session==null||!session.files.canSave(file))return;
        openDocument(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,file.getName()),file);
    }
    private void openDocument(Intent intent,java.io.File toSave){
        if(!ready||session==null||documentSession!=null)return;
        documentSession=session;documentToSave=toSave;releaseKeys();
        // 使用独立请求号，防止旧会话的迟到结果覆盖当前正在选择的文件。
        documentRequest=nextDocumentRequest++;
        if (nextDocumentRequest > 0xffff) nextDocumentRequest = 1000;
        pictureInPicture.choosingDocument(true);updatePictureInPicture();
        try{startActivityForResult(intent,documentRequest);mainHandler.postDelayed(documentTimeout,5*60*1000);}
        catch(android.content.ActivityNotFoundException error){documentSession=null;documentToSave=null;pictureInPicture.choosingDocument(false);updatePictureInPicture();controlFeedback(L10n.tr("此设备没有可用的文件选择器"));}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(appUpdateInstaller.onActivityResult(request,data))return;
        if(documentSession==null||request!=documentRequest)return;
        NativeSession source=documentSession;java.io.File saved=documentToSave;
        documentSession=null;documentToSave=null;mainHandler.removeCallbacks(documentTimeout);
        pictureInPicture.choosingDocument(false);updatePictureInPicture();
        if(source!=session||!ready||result!=RESULT_OK||data==null)return;
        if(saved==null)source.sendFiles(pickedFiles(data));
        else if(isDocumentUri(data.getData()))source.saveFile(saved,data.getData());
    }
    static Set<Uri> pickedFiles(Intent data){
        Set<Uri> uris=new LinkedHashSet<>();
        ClipData clip=data.getClipData();
        if(clip!=null)for(int i=0;i<clip.getItemCount();i++){
            Uri uri=clip.getItemAt(i).getUri();
            if(isDocumentUri(uri))uris.add(uri);
        }
        // 单选提供者可能只返回 data，多选时也有提供者在两处返回同一个 URI。
        if(isDocumentUri(data.getData()))uris.add(data.getData());
        return uris;
    }
    private static boolean isDocumentUri(Uri uri){
        // 只接受系统文档提供者返回的授权 URI，避免读取或覆盖任意本地路径。
        return uri!=null&&"content".equals(uri.getScheme())&&!TextUtils.isEmpty(uri.getAuthority());
    }
    @Override public void fileBrowserChanged(JSONObject event) {
        if (ready && controls != null) controls.fileBrowserChanged(event);
    }
    @Override public void filesChanged(String feedback){
        if(!ready||session==null)return;
        if (controls != null) controls.filesChanged();
        if(!feedback.isEmpty())toast(feedback);
    }
    @Override public void controlFeedback(String message){
        toast(message);
    }

    private boolean keymapSyncBusy() {
        return pendingKeymapUploadReqId != -1 || pendingKeymapFetchReqId != -1;
    }

    private void refreshKeymapSyncUi() {
        if (controls != null) controls.refreshSessionControls();
    }

    private void uploadKeymapToComputer() {
        if (session == null || !ready) { toast(L10n.tr("请先连接电脑")); return; }
        if (session.isViewOnly() || (video != null && video.isViewOnly())) {
            toast(L10n.tr("仅观看模式不可上传按键方案"));
            return;
        }
        if (keymapSyncBusy()) {
            toast(L10n.tr("正在同步，请稍候"));
            refreshKeymapSyncUi();
            return;
        }
        try {
            String floatingRaw = getSharedPreferences("floating_keymap_v1", MODE_PRIVATE).getString("state", "");
            if (floatingRaw == null || floatingRaw.isEmpty()) {
                keymapStore.save();
                floatingRaw = getSharedPreferences("floating_keymap_v1", MODE_PRIVATE).getString("state", "");
            }
            if (floatingRaw == null || floatingRaw.isEmpty()) {
                toast(L10n.tr("按键方案保存失败"));
                return;
            }
            JSONObject data = new JSONObject();
            data.put("floating_keymap", floatingRaw);
            String kbProfile = effectiveKeymapKeyboardProfile();
            data.put(keymapKeyboardField(), kbProfile == null ? "" : kbProfile);
            data.put("source_platform", "android");
            // 先预检 data 的 UTF-8 字节数，超限时给出精确提示而不是笼统失败。
            int dataBytes = data.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (dataBytes > KEYMAP_DATA_LIMIT_BYTES) {
                toast(L10n.format("方案数据过大（{0} 字节，上限 56000 字节），请精简按键后再试", dataBytes));
                return;
            }
            JSONObject req = new JSONObject();
            req.put("type", "keymap_vault");
            req.put("version", 1);
            req.put("op", "put");
            int requestId = nextKeymapVaultRequestId();
            req.put("request_id", requestId);
            req.put("updated_at", System.currentTimeMillis());
            req.put("data", data);
            String payload = req.toString();
            if (payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > KEYMAP_FRAME_LIMIT_BYTES) {
                toast(L10n.format("方案数据过大（{0} 字节，上限 56000 字节），请精简按键后再试", dataBytes));
                return;
            }
            if (keymapUploadTimeout != null) mainHandler.removeCallbacks(keymapUploadTimeout);
            // 先登记 pending 与超时，再异步发送；发送回调只负责失败回滚。
            pendingKeymapUploadReqId = requestId;
            localKeymapRevision = keymapStore.revision();
            toast(L10n.tr("正在上传按键方案…"));
            refreshKeymapSyncUi();
            keymapUploadTimeout = () -> {
                if (pendingKeymapUploadReqId != requestId) return;
                pendingKeymapUploadReqId = -1;
                keymapUploadTimeout = null;
                refreshKeymapSyncUi();
                toast(L10n.tr("电脑端未确认上传，请确认被控端已升级到 1.8.1+"));
            };
            mainHandler.postDelayed(keymapUploadTimeout, 6000);
            session.sendKeymapVault(payload, sent -> {
                if (pendingKeymapUploadReqId != requestId || sent) return;
                pendingKeymapUploadReqId = -1;
                if (keymapUploadTimeout != null) mainHandler.removeCallbacks(keymapUploadTimeout);
                keymapUploadTimeout = null;
                refreshKeymapSyncUi();
                toast(L10n.tr("方案过大或发送失败"));
            });
        } catch (Exception e) {
            toast(L10n.tr("上传失败，请重试"));
        }
    }

    private void fetchKeymapFromComputer() {
        if (session == null || !ready) { toast(L10n.tr("请先连接电脑")); return; }
        if (keymapSyncBusy()) {
            toast(L10n.tr("正在同步，请稍候"));
            refreshKeymapSyncUi();
            return;
        }
        try {
            JSONObject req = new JSONObject();
            req.put("type", "keymap_vault");
            req.put("version", 1);
            req.put("op", "get");
            int requestId = nextKeymapVaultRequestId();
            req.put("request_id", requestId);
            String payload = req.toString();
            if (keymapFetchTimeout != null) mainHandler.removeCallbacks(keymapFetchTimeout);
            fetchKeymapBaseRevision = keymapStore.revision();
            localKeymapRevision = fetchKeymapBaseRevision;
            pendingKeymapFetchReqId = requestId;
            toast(L10n.tr("正在从电脑拉取按键方案…"));
            refreshKeymapSyncUi();
            keymapFetchTimeout = () -> {
                if (pendingKeymapFetchReqId != requestId) return;
                pendingKeymapFetchReqId = -1;
                keymapFetchTimeout = null;
                refreshKeymapSyncUi();
                toast(L10n.tr("电脑端未响应，请确认被控端已升级到 1.8.1+"));
            };
            mainHandler.postDelayed(keymapFetchTimeout, 6000);
            session.sendKeymapVault(payload, sent -> {
                if (pendingKeymapFetchReqId != requestId || sent) return;
                pendingKeymapFetchReqId = -1;
                if (keymapFetchTimeout != null) mainHandler.removeCallbacks(keymapFetchTimeout);
                keymapFetchTimeout = null;
                refreshKeymapSyncUi();
                toast(L10n.tr("拉取按键方案失败"));
            });
        } catch (Exception error) {
            toast(L10n.tr("拉取按键方案失败"));
        }
    }

    @Override public void keymapVaultReceived(JSONObject event) {
        if (!"reply".equals(event.optString("op"))) return;
        int requestId = event.optInt("request_id", -1);
        if (requestId == pendingKeymapUploadReqId && pendingKeymapUploadReqId != -1) {
            pendingKeymapUploadReqId = -1;
            if (keymapUploadTimeout != null) mainHandler.removeCallbacks(keymapUploadTimeout);
            keymapUploadTimeout = null;
            refreshKeymapSyncUi();
            if (event.optBoolean("ok", false)) {
                toast(L10n.tr("已上传到电脑中转存档"));
            } else {
                toast(keymapVaultError(event.optString("error", ""), true));
            }
            return;
        }
        if (requestId != pendingKeymapFetchReqId || pendingKeymapFetchReqId == -1) return;
        pendingKeymapFetchReqId = -1;
        if (keymapFetchTimeout != null) mainHandler.removeCallbacks(keymapFetchTimeout);
        keymapFetchTimeout = null;
        refreshKeymapSyncUi();
        if (!event.optBoolean("ok", false)) {
            toast(keymapVaultError(event.optString("error", ""), false));
            return;
        }
        try {
            JSONObject data = event.optJSONObject("data");
            if (data == null || data.length() == 0) {
                toast(L10n.tr("电脑端暂无已保存的按键方案"));
                return;
            }
            boolean layoutChanged = keymapStore.revision() != localKeymapRevision;
            boolean floatingApplied = false;
            String floating = data.optString("floating_keymap", "");
            if (!layoutChanged && !floating.isEmpty()) {
                JSONObject state = new JSONObject(floating);
                if (state.optJSONArray("profiles") != null) {
                    getSharedPreferences("floating_keymap_v1", MODE_PRIVATE).edit()
                            .putString("state", floating).apply();
                    keymapStore.reload();
                    if (keymapOverlay != null) syncKeymapOverlay();
                    floatingApplied = true;
                }
            }
            String field = keymapKeyboardField();
            if (data.has(field) && data.opt(field) instanceof String) {
                String profile = data.optString(field, "");
                preferences.edit().putString(mappingKey(true), profile).apply();
                loadKeyboardMapping();
            }
            if (layoutChanged) {
                toast(L10n.tr("拉取期间本地布局已修改，已保留本地修改（可再次拉取）"));
            } else if (floatingApplied || data.has(field)) {
                toast(L10n.tr("已同步电脑的按键方案"));
            } else {
                toast(L10n.tr("电脑端暂无已保存的按键方案"));
            }
        } catch (Exception error) {
            toast(L10n.tr("同步数据无效"));
        }
    }

    private String keymapVaultError(String error, boolean upload) {
        if ("too_large".equals(error)) return L10n.tr("按键方案过大，电脑端拒绝保存");
        if ("storage_unavailable".equals(error)) return L10n.tr("电脑端存档写入失败，请检查被控端磁盘");
        if ("frontend_unavailable".equals(error)) return L10n.tr("电脑被控端当前无前台界面可用，请打开电脑端界面后重试");
        if ("unsupported_op".equals(error)) return L10n.tr("电脑端不支持该操作，请升级至最新版");
        return upload ? L10n.tr("上传失败：") + error : L10n.tr("拉取失败：") + error;
    }
    private void pasteClipboardOneTap() {
        NativeSession target = session;
        if (!ready || target == null || (video != null && video.isViewOnly())) return;
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        String text = "";
        try {
            ClipData clip = clipboard.getPrimaryClip();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    CharSequence item = clip.getItemAt(i).getText();
                    if (!TextUtils.isEmpty(item)) {
                        text = item.toString();
                        break;
                    }
                }
            }
        } catch (SecurityException denied) {
            toast(L10n.tr("无法访问剪贴板，请重试。"));
            return;
        }
        if (text.isEmpty()) {
            clipboard();
            return;
        }
        target.pasteClipboardText(text, hostPlatform);
    }

    private void updateClipboardFocus() {
        if (session == null) return;
        View decor = clipboardDialog != null && clipboardDialog.isShowing() ? clipboardDialog.getDecorView() : null;
        boolean focused = hasWindowFocus() || (decor != null && decor.hasWindowFocus());
        session.clipboardSync.setFocused(focused && foreground && resumed && ready && hasNetworkConsent() &&
                "session".equals(page) && !pictureInPictureUi && !isInPictureInPictureMode() &&
                !session.isClosed() && !session.isViewOnly(), sessionDefaults.getBoolean(CLIPBOARD_SYNC, true));
    }

    private Switch clipboardSwitch(LinearLayout panel, boolean enabled) {
        Switch sync = new Switch(this);
        sync.setText(L10n.tr("双向自动同步文本剪贴板"));
        ui.styleSwitch(sync, true);
        sync.setSingleLine(false);
        sync.setSwitchPadding(dp(8));
        sync.setChecked(enabled);
        panel.addView(sync);
        TextView hint = text(L10n.tr("默认开启。返回前台时会发送新复制的文本。远端复制的文本会覆盖本机剪贴板。"), 12, false);
        hint.setTextColor(SessionControls.GLASS_TEXT_SECONDARY);
        panel.addView(hint);
        return sync;
    }

    private void clipboard() {
        NativeSession target = session;
        if (!ready || target == null || target.isViewOnly()) return;
        java.util.function.BooleanSupplier active = () -> ready && session == target && !target.isClosed() && !target.isViewOnly();
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("剪贴板"));
        LinearLayout panel = column();
        Switch sync = clipboardSwitch(panel, target.clipboardSync.enabled());
        sync.setOnCheckedChangeListener((button, checked) -> {
            if (!active.getAsBoolean()) return;
            if (checked) updateClipboardFocus();
            target.clipboardSync.setEnabled(checked);
            if (checked == target.clipboardSync.enabled())
                sessionDefaults.edit().putBoolean(CLIPBOARD_SYNC, checked).apply();
            button.setChecked(target.clipboardSync.enabled());
            if (controls != null) controls.refreshSessionControls();
        });
        ui.gap(panel, 10);
        EditText input = dialog.input(L10n.tr("要发送到远端的文本"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSingleLine(false);
        input.setMinLines(2);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        panel.addView(input, new LinearLayout.LayoutParams(-1, -2));
        ui.gap(panel, 10);
        TextView feedback = text("", 12, false);
        feedback.setTextColor(SessionControls.GLASS_TEXT_SECONDARY);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout first = row(), second = row(), third = row();
        panel.addView(first);
        ui.gap(panel, 6);
        panel.addView(second);
        ui.gap(panel, 6);
        panel.addView(third);
        ui.gap(panel, 6);
        panel.addView(feedback);
        clipboardAction(first, L10n.tr("从本机粘贴"), () -> {
            if (!active.getAsBoolean()) return;
            try {
                String value = ClipboardSync.text(getSystemService(ClipboardManager.class).getPrimaryClip());
                if (!value.isEmpty()) {
                    input.setText(value);
                    feedback.setText("");
                } else {
                    feedback.setText(L10n.tr("剪贴板中没有文本"));
                }
            } catch (SecurityException denied) {
                feedback.setText(L10n.tr("无法访问剪贴板，请重试。"));
            }
        });
        clipboardAction(first, L10n.tr("发送文本"), () -> {
            if (!active.getAsBoolean()) return;
            target.sendClipboard(input.getText().toString(), error -> {
                if (active.getAsBoolean()) feedback.setText(error.isEmpty() ? L10n.tr("已发送，请在远端粘贴") : error);
            });
        });
        clipboardAction(second, L10n.tr("粘贴到远端"), () -> { if (active.getAsBoolean()) shortcut(86); });
        clipboardAction(second, L10n.tr("复制到本机"), () -> {
            if (!active.getAsBoolean()) return;
            if (remoteClipboard.isEmpty()) { feedback.setText(L10n.tr("尚未收到远端文本")); return; }
            try {
                target.clipboardSync.copy(remoteClipboard);
                feedback.setText(L10n.tr("已复制远端文本"));
            } catch (SecurityException denied) {
                feedback.setText(L10n.tr("复制失败，请重试"));
            }
        });
        clipboardAction(third, L10n.tr("同步并粘贴"), () -> {
            if (!active.getAsBoolean()) return;
            String value = input.getText().toString();
            if (value.isEmpty()) { feedback.setText(L10n.tr("剪贴板中没有文本")); return; }
            target.pasteClipboardText(value, hostPlatform, false);
            dialog.dismiss();
        });
        clipboardAction(third, "Shift+Ins " + L10n.tr("终端粘贴"), () -> {
            if (!active.getAsBoolean()) return;
            String value = input.getText().toString();
            if (value.isEmpty()) { feedback.setText(L10n.tr("剪贴板中没有文本")); return; }
            target.pasteClipboardText(value, hostPlatform, true);
            dialog.dismiss();
        });
        clipboardDialog = dialog;
        ViewTreeObserver.OnWindowFocusChangeListener focusListener = focused -> updateClipboardFocus();
        panel.getViewTreeObserver().addOnWindowFocusChangeListener(focusListener);
        dialog.add(panel)
                .buttons(L10n.tr("关闭"), null, false, null)
                .setOnDismiss(() -> {
                    ViewTreeObserver observer = panel.getViewTreeObserver();
                    if (observer.isAlive()) observer.removeOnWindowFocusChangeListener(focusListener);
                    if (clipboardDialog == dialog) clipboardDialog = null;
                    updateClipboardFocus();
                })
                .show();
    }

    private void clipboardAction(LinearLayout row, String label, Runnable action) {
        TextView button = ui.glassButton(label, SessionControls.GLASS_TEXT_PRIMARY,
                SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE, action);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1);
        if (row.getChildCount() > 0) lp.setMarginStart(dp(8));
        row.addView(button, lp);
    }
    void licenseDocument(String route,String title,String value,Runnable back){
        installRoot(route,false);navigation(title,back);
        // Bound each selectable accessibility node while keeping every character of long notices.
        java.util.List<String> chunks=new java.util.ArrayList<>();
        for(int start=0;start<value.length();){int end=Math.min(start+4000,value.length());if(end<value.length()){int newline=value.lastIndexOf('\n',end-1);if(newline>start)end=newline+1;else if(end-1>start&&Character.isHighSurrogate(value.charAt(end-1)))end--;}if(end<=start)end=Math.min(start+1,value.length());chunks.add(value.substring(start,end));start=end;}
        ListView paragraphs=new ListView(this);paragraphs.setId(R.id.page_scroll);paragraphs.setBackgroundColor(ui.surface);paragraphs.setDivider(null);paragraphs.setClipToPadding(false);paragraphs.setPadding(0,dp(8),0,dp(8));ui.hideScrollbars(paragraphs);
        paragraphs.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,chunks){
            @Override public View getView(int position,View reuse,ViewGroup parent){
                TextView item=(TextView)super.getView(position,reuse,parent);item.setTextColor(ui.ink);item.setTextSize(16);item.setAutoLinkMask(android.text.util.Linkify.WEB_URLS);item.setText(getItem(position));item.setTextIsSelectable(true);item.setLinksClickable(true);item.setLinkTextColor(ui.blue);item.setPadding(dp(16),dp(8),dp(16),dp(8));return item;
            }
        });root.addView(paragraphs,new LinearLayout.LayoutParams(-1,0,1));
    }
    private void ensureSignaling(){
        if(!foreground||!preferences.getBoolean("networkConsent",false))return;
        if(signaling!=null&&!signaling.isClosed()&&signalingServer.equals(serverKey())
                && signaling.proxyRemoteSession == preferences.getBoolean(NativeSession.SESSION_PROXY_PREFERENCE, false)
                && signaling.signalingProxy.equals(preferences.getString(NativeSession.PROXY_PREFERENCE, ""))) return;
        if(!announcementServer.equals(serverKey())){announcementInbox.reset();announcementServer=serverKey();}
        stopSignaling();signalState=0;signalError="";signalingServer=serverKey();
        signaling=new NativeSession(this,host,port,"","",this);
        renderSignaling();signaling.start();
    }
    private void stopSignaling(){
        mainHandler.removeCallbacks(presenceTick);recentPresence.setConnected(false,android.os.SystemClock.elapsedRealtime());
        announcementInbox.setConnected(false);
        if(signaling!=null)signaling.close();
        signaling=null;signalingServer="";localIdentity="";signalState=-1;signalError="";renderSignaling();
    }
    private void renderSignaling(){
        boolean consent=preferences.getBoolean("networkConsent",false);
        boolean connected=consent&&signalError.isEmpty()&&signalState==1;
        String label;int tint=ui.warning,background=ui.warningSurface,dotColor=ui.statusOrange;
        if(!consent)label=L10n.tr("等待隐私授权");
        else if(!signalError.isEmpty()){label=signalError.contains("TLS")?L10n.tr("证书校验失败 · 点击重试"):L10n.tr("连接失败 · 点击重试");tint=ui.red;background=ui.errorSurface;dotColor=ui.statusRed;}
        else if(connected){label=L10n.tr("已连接服务器");tint=ui.green;background=ui.successSurface;dotColor=ui.statusGreen;}
        else if(signalState==7)label=L10n.tr("服务器升级中");
        else label=signalState==0?L10n.tr("正在连接服务器…"):signalState==4?L10n.tr("正在重连服务器…"):L10n.tr("未连接服务器 · 点击重试");
        if(signalBadge!=null){
            android.graphics.drawable.Drawable dot=ui.statusDotDrawable(dotColor,6);
            signalBadge.setCompoundDrawablesRelative(dot,null,null,null);signalBadge.setCompoundDrawablePadding(dp(7));
            signalBadge.setText(label);signalBadge.setTextColor(tint);
            GradientDrawable pill=ui.pillBackground(background,ui.line,999);
            signalBadge.setBackground(new InsetDrawable(pill,0,dp(5),0,dp(5)));
            // InsetDrawable 会覆盖 View padding，需在 setBackground 之后补回胶囊左右内边距
            signalBadge.setPadding(dp(12),dp(5),dp(12),dp(5));
            signalBadge.setContentDescription(signalError.isEmpty()?label:signalError+L10n.tr("，点击重试"));
        }
        if(identitySummary!=null)identitySummary.setText(!consent?L10n.tr("完成隐私授权后登记本机身份"):!localIdentity.isEmpty()?L10n.format("本机 ID  {0}",localIdentity):!signalError.isEmpty()?signalError:L10n.tr("正在获取本机 ID…"));
    }
    @Override public void signaling(int state,String deviceId){
        signalState=state;localIdentity=deviceId;signalError="";renderSignaling();
        if(state==1&&session!=null&&!ready)session.connectAs(deviceId);
        long now=android.os.SystemClock.elapsedRealtime();recentPresence.watch(history.list(serverKey()),now);
        recentPresence.setConnected(foreground&&preferences.getBoolean("networkConsent",false)&&state==1&&!deviceId.isEmpty(),now);
        mainHandler.removeCallbacks(presenceTick);if(recentPresence.isConnected())mainHandler.postDelayed(presenceTick,1000);
        if(preferences.getBoolean("networkConsent",false)){announcementInbox.configure(host,port,deviceId);announcementInbox.setConnected(state==1);}
    }
    @Override public void presence(JSONObject message){recentPresence.receive(message,android.os.SystemClock.elapsedRealtime());}
    @Override public void status(String value){if(session!=null&&status!=null)status.setText(value);}
    @Override public void connected(){
        // Transport readiness can be reported again after ICE changes its selected path.
        // The first success consumes pendingPassword; a duplicate must not save it again.
        if(session==null||ready)return;ready=true;if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}
        boolean usedPreferredLan=lanPreferredActive;
        String savedOriginId = usedPreferredLan ? lanOriginId : connectedRemote;
        clearLanFallback();
        if(lanDiscovery!=null)lanDiscovery.stop();
        if(!usedPreferredLan){
            try{history.save(serverKey(),connectedRemote,connectedRemote,hostPlatform,rememberPassword,pendingPassword,session.verifiedKey);}catch(Exception error){toast(L10n.tr("密码保存失败，本次连接仍可使用"));}
        } else if(!savedOriginId.isEmpty()) {
            try{
                JSONObject existing = history.find(serverKey(), savedOriginId);
                String keepName = existing != null ? existing.optString("name", savedOriginId) : savedOriginId;
                history.metadata(serverKey(), savedOriginId, keepName, hostPlatform);
            }catch(Exception ignored){}
        }
        pendingPassword="";
        history.wakeProfile(serverKey(), savedOriginId.isEmpty() ? connectedRemote : savedOriginId, wakeOffer, true);
        sessionScreen();
        if(usedPreferredLan)toast(L10n.tr("已优选局域网直连"));
        windowsUnlockChanged();
        if (session.isViewOnly()) controls.showViewOnlyNotice();
        restoreMicrophoneIfReady();
        if(!canUsePictureInPicture())prepareBackgroundSession(true);
        if(videoSettings.supported&&videoSettings.requestId==0)updateVideoSettings(videoSettings.selection, 0);
        // 对齐 iOS 个人定制版策略：不在连接自建/定制被控端时按 version.json 误报“被控端版本过低”弹窗，也不发起多余版本请求。
    }
    @Override public void ended(String reason){
        if(session!=null){
            if(tryLanFallback(reason))return;
            end(reason);
        }
    }
    void copyDiagnostics(boolean failure) {
        String directory = new java.io.File(getNoBackupFilesDir(), "diagnostics").getAbsolutePath();
        String report = NativeSession.diagnosticReport(directory, host, port, failure);
        if (report.isEmpty()) { toast(L10n.tr("复制失败，请重试")); return; }
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("CrossDesk",
                "CrossDesk " + applicationVersion() + " (Android)\n" + report));
        toast(L10n.tr("已复制到剪贴板"));
    }

    @Override public void signalingEnded(String reason){
        stopSignaling();signalError=reason;renderSignaling();
        if(session!=null&&!ready&&!connectedRemote.contains(":"))end(reason);
    }
    @Override public void hostKeyChanged(String oldKey,String newKey){
        if(session==null)return;
        String originId = lanOriginId.isEmpty() ? connectedRemote : lanOriginId;
        clearLanFallback();
        boolean viewOnly=session.isViewOnly();
        String id=originId;
        end("");
        if(!foreground || !newKey.matches("[0-9a-f]{64}"))return;
        String keys=oldKey+"\n->\n"+newKey;
        new AlertDialog.Builder(this).setMessage(L10n.tr("设备身份已变化。核对以下公钥指纹后，重新输入密码。")+"\n"+keys)
            .setNegativeButton(L10n.tr("取消"),null)
            .setNeutralButton(L10n.tr("复制指纹"),(d,w)->getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("CrossDesk",keys)))
            .setPositiveButton(L10n.tr("连接新设备"),(d,w)->{expectedHostKey=newKey;passwordSheet(id,"",true,viewOnly);}).show();
    }
    @Override public void passwordRejected(){
        if(session==null)return;
        String originId = lanOriginId.isEmpty() ? connectedRemote : lanOriginId;
        clearLanFallback();
        String id=originId;boolean remember=rememberPassword;
        boolean viewOnly=session.isViewOnly();
        // 保存的密码被拒后写入标记，避免下次连接继续用旧密码重试。
        if (!ready && session.savedCredential && !history.rejectSavedPassword(serverKey(), id))
            toast(L10n.tr("保存失败，请重试"));
        end("");
        if(foreground)passwordSheet(id,L10n.tr("访问密码错误，请重新输入"),remember,viewOnly);
    }
    private void cancelVideoSettingsTimeout(){if(videoSettingsTimeout!=null)mainHandler.removeCallbacks(videoSettingsTimeout);videoSettingsTimeout=null;}
    private void showRemoteUpdate(){
        // 对齐 iOS 个人定制版策略：已禁用“被控端版本过低”模态提示，保留 RemoteVersionCheck 供 AppUpdateChecker 与单测复用。
    }
    private void resetRemoteVersionCheck(){
        remoteVersionCheck.reset();
        if(remoteUpdateDialog!=null){remoteUpdateDialog.dismiss();remoteUpdateDialog=null;}
    }
    private void cancelDisplayResolutionTimeout(){if(displayResolutionTimeout!=null)mainHandler.removeCallbacks(displayResolutionTimeout);displayResolutionTimeout=null;}
    private void updateDisplayResolution(RemoteDisplayResolutions.Mode mode){
        if(!ready||session==null||!hasNetworkConsent())return;
        RemoteDisplayResolutions.Display display=displayResolutions.display(selectedDisplay);
        if(!displayResolutions.pending&&display!=null&&display.supports(mode)&&display.current.same(mode)){
            session.rememberDisplayResolution(display);return;
        }
        RemoteDisplayResolutions.Request request=displayResolutions.begin(selectedDisplay,mode);if(request==null)return;
        cancelDisplayResolutionTimeout();session.displayResolution(request);
        if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);
        displayResolutionTimeout=()->{displayResolutions.expire(request.id);if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);};
        mainHandler.postDelayed(displayResolutionTimeout,10000);
    }
    @Override public void displayResolutionFailed(long requestId){
        displayResolutions.expire(requestId);
        if(!displayResolutions.pending)cancelDisplayResolutionTimeout();
        if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);
    }
    private RemoteVideoSettings loadVideoDefaults(SharedPreferences defaults) {
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        return new RemoteVideoSettings(defaults, Math.max(metrics.widthPixels, metrics.heightPixels));
    }
    private void resetVideoSettings(){
        cancelDisplayResolutionTimeout();displayResolutions=new RemoteDisplayResolutions();
        cancelVideoSettingsTimeout();
        videoSettings = loadVideoDefaults(sessionDefaults);
    }
    private void persistVideoSettings(RemoteVideoSettings.Values values){
        if(values==null||!values.valid())return;
        sessionDefaults.edit()
                .putInt(RemoteVideoSettings.DEFAULT_QUALITY,values.quality)
                .putInt(RemoteVideoSettings.DEFAULT_FRAME_RATE,values.frameRate)
                .putInt("videoPreference",values.preference)
                .putInt(RemoteVideoSettings.DEFAULT_MAX_BITRATE,values.maxBitrateBps)
                .apply();
    }
    private void updateVideoSettings(RemoteVideoSettings.Values value, int saveFields){
        if(!ready||session==null||!hasNetworkConsent())return;
        long request=videoSettings.begin(value, saveFields);
        if(request<0){
            if(videoSettings.supported&&!videoSettings.highFrameRate&&value.frameRate>60)
                toast(L10n.tr("对方设备不支持高帧率采集（最高 60 fps）"));
            return;
        }
        cancelVideoSettingsTimeout();if(controls!=null)controls.videoSettings(videoSettings);session.videoSettings(value,request);
        videoSettingsTimeout=()->{videoSettings.expire(request);if(controls!=null)controls.videoSettings(videoSettings);};mainHandler.postDelayed(videoSettingsTimeout,5000);
    }
    @Override public void cursorChanged(int shape, RemoteCursorBitmap bitmap, boolean positionUpdate) {
        if (video == null || session == null) return;
        video.setCursor(shape, bitmap);
        if (positionUpdate) video.setHostCursor(session.cursorDisplay, session.cursorX, session.cursorY);
    }
    @Override public void data(JSONObject message){
        if(session==null)return;
        if (message.optInt("type", -1) == 24) {
            JSONObject focus = message.optJSONObject("text_focus");
            if (session.consumeTextFocus(focus, selectedDisplay) && controls != null && acceptsRemoteKeys())
                controls.showKeyboardForTextField();
            return;
        }
        if(message.optInt("type",-1)==3||message.optInt("type",-1)==16){
            RemoteDisplayResolutions.Display confirmed=displayResolutions.receive(message);
            if(confirmed!=null&&session!=null)session.rememberDisplayResolution(confirmed);
            if(!displayResolutions.pending)cancelDisplayResolutionTimeout();
            if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);
            if(message.optInt("type",-1)==16)return;
        }
        if(message.optInt("type",-1)==5){JSONObject service=message.optJSONObject("service_status");remoteServiceAvailable=service!=null&&service.optBoolean("available",false);return;}
        if(message.optInt("type",-1)==12){
            if(!ready)return;
            videoSettings.receive(message);
            if(!videoSettings.pending){
                cancelVideoSettingsTimeout();
                if(!videoSettings.failed)persistVideoSettings(videoSettings.applied);
            }
            if(controls!=null)controls.videoSettings(videoSettings);
            return;
        }
        JSONObject info=message.optJSONObject("host_info");
        if(info!=null){
            if (selectedDisplay != session.selectedDisplay) showDisplay(session.selectedDisplay);
            hostPlatform=info.optString("platform","");loadKeyboardMapping();JSONArray list=info.optJSONArray("displays");if(list!=null)displays=list;history.metadata(serverKey(),connectedRemote,info.optString("host_name"),hostPlatform);
            wakeOffer = info.optJSONObject("wake_on_lan");
            if (ready) history.wakeProfile(serverKey(), connectedRemote, wakeOffer, true);
            if(controls!=null)controls.setHostPlatform(hostPlatform);
            if(keymapOverlay!=null)keymapOverlay.setPlatform(hostPlatform);
            syncKeyboardCapture();
            if(video!=null)video.refreshCursorVisibility();
            if(controls!=null)controls.refreshTouchCapability();
            boolean wasSupported=videoSettings.supported;videoSettings.setSupported(info.optBoolean("supports_video_settings", false), info.optBoolean("supports_high_frame_rate", false));
            if(!videoSettings.supported)cancelVideoSettingsTimeout();
            if(controls!=null)controls.videoSettings(videoSettings);
            if(videoSettings.supported&&!wasSupported)updateVideoSettings(videoSettings.selection, 0);
            // 对齐 iOS 个人定制版策略：不触发被控端版本过低检查与弹窗。
            restoreMicrophoneIfReady();
        }
    }
    private void dismissWindowsUnlock() {
        if (windowsUnlockDialog != null) windowsUnlockDialog.dismiss();
        windowsUnlockDialog = null;
    }
    @Override public void windowsUnlockChanged() {
        NativeSession current = session;
        if (current == null || !current.hasWindowsUnlockOffer()) { dismissWindowsUnlock(); return; }
        if (windowsUnlockDialog != null || !ready || !foreground || !resumed || pictureInPictureUi ||
                isInPictureInPictureMode() || current.isViewOnly() || !hasNetworkConsent() || isFinishing()) return;
        if (current.trySavedWindowsUnlock()) return;
        releaseKeys();
        if (controls != null) { controls.closeKeyboard(); controls.cancelMouseInput(); }
        if (video != null) video.releaseMouse();
        MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("远端 Windows 已锁屏"));
        LinearLayout content = column();
        EditText password = dialog.input(L10n.tr("Windows 账号密码"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        content.addView(password, ui.size(-1, 48));
        TextView pinHint = text(L10n.tr("无密码微软账户或 Windows Hello PIN 无法通过此弹窗自动解锁，请在锁屏画面直接点选输入框输入 PIN。使用自动解锁请输入账户完整微软密码（非 PIN）。"), 12, false);
        pinHint.setTextColor(SessionControls.GLASS_TEXT_SECONDARY);
        ui.gap(content, 8);
        content.addView(pinHint);
        CheckBox blank = dialog.checkBox(L10n.tr("此账号未设置密码"), current.hasBlankUnlockDraft());
        blank.setOnCheckedChangeListener((button, checked) -> {
            password.setEnabled(!checked);
            if (checked) password.setText("");
        });
        password.setEnabled(!blank.isChecked());
        if (current.unlockAllowsBlank) content.addView(blank);
        CheckBox useDraft = dialog.checkBox("", false);
        if (current.hasUnlockDraft() && !current.hasBlankUnlockDraft()) {
            useDraft.setText(L10n.tr("确认使用已填写的密码解锁此 Windows 账号"));
            useDraft.setOnCheckedChangeListener((button, checked) -> {
                if (checked) { blank.setChecked(false); password.setText(""); }
                password.setVisibility(checked ? View.GONE : View.VISIBLE);
                blank.setVisibility(checked ? View.GONE : View.VISIBLE);
            });
            useDraft.setChecked(true);
            content.addView(useDraft, 0);
        }
        password.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (s.length() > 0 && useDraft.isChecked()) useDraft.setChecked(false);
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        CheckBox remember = dialog.checkBox(L10n.tr("下次直接登录"), current.hasUnlockDraft());
        content.addView(remember);
        TextView saveHint = text(L10n.tr("保存在本机，供解锁此设备上的账号时使用。"), 12, false);
        saveHint.setTextColor(SessionControls.GLASS_TEXT_SECONDARY);
        content.addView(saveHint);
        content.addView(ui.action(L10n.tr("在 Windows 登录界面使用 PIN"), SessionControls.GLASS_ACCENT, this::dismissWindowsUnlock));
        windowsUnlockDialog = dialog;
        dialog.add(content)
                .buttonsKeepOpen(L10n.tr("取消"), L10n.tr("解锁"), false, () -> {
                    if (current == session && current.confirmWindowsUnlock(password.getText().toString(),
                            blank.isChecked(), remember.isChecked(), useDraft.isChecked())) dialog.dismiss();
                    else toast(L10n.tr("无法提交 Windows 密码。"));
                })
                .setOnDismiss(() -> {
                    password.setText("");
                    if (current.hasWindowsUnlockOffer()) current.cancelWindowsUnlock();
                    if (windowsUnlockDialog == dialog) windowsUnlockDialog = null;
                    syncKeyboardCapture();
                });
        if (dialog.window() != null) dialog.window().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private void dismissPrivacyUnlockDialog() {
        if (privacyUnlockDialog != null) { privacyUnlockDialog.dismiss(); privacyUnlockDialog = null; }
    }
    private static final int MICROPHONE_PERMISSION = 44;
    private NativeSession microphonePermissionSession;
    private long microphonePermissionRequest;
    private void restoreMicrophoneIfReady() {
        if (session != null && ready && foreground && !pictureInPictureUi && !isInPictureInPictureMode() &&
                !isFinishing() && hasNetworkConsent()) session.restoreMicrophoneIfReady();
    }
    private void toggleMicrophone() {
        if (session == null || !ready || !foreground || pictureInPictureUi) return;
        if (session.microphonePending()) { session.disableMicrophone(); return; }
        long request = session.beginMicrophone();
        if (request == 0) return;
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            session.microphonePermission(request, true);
        } else {
            microphonePermissionSession = session;
            microphonePermissionRequest = request;
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, MICROPHONE_PERMISSION);
        }
    }
    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != MICROPHONE_PERMISSION) return;
        if (session != null && session == microphonePermissionSession && foreground && !pictureInPictureUi)
            session.microphonePermission(microphonePermissionRequest,
                    results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED);
        microphonePermissionSession = null;
    }
    @Override public void microphoneChanged() {
        if (controls != null) controls.refreshSessionControls();
    }
    @Override public void privacyChanged() {
        if (controls != null && session != null) controls.privacyScreen(session.privacyScreen);
        if (!ready || session == null || !session.privacyScreen.unlockNotice) {
            dismissPrivacyUnlockDialog(); return;
        }
        if (!foreground || !resumed || isDestroyed() || pictureInPictureUi || isInPictureInPictureMode() || isFinishing()) return;
        if (privacyUnlockDialog == null) {
            releaseKeys();
            if (keymapOverlay != null) keymapOverlay.releaseAllInputs();
            if (controls != null) { controls.closeKeyboard(); controls.releaseTransientInputs(); }
            if (video != null) video.releaseMouse();
            MobileUi.GlassDialog dialog = ui.glassDialog(L10n.tr("隐私屏已被解锁"))
                    .message(L10n.tr("被控端已通过组合键解除隐私屏。点击“锁定”将重新开启隐私屏，并禁止本机使用组合键解锁。"))
                    .setCancelable(false);
            TextView ackBtn = ui.glassButton(L10n.tr("确认"), SessionControls.GLASS_TEXT_PRIMARY,
                    SessionControls.GLASS_CONTROL, SessionControls.GLASS_HAIRLINE, () -> {
                        if (session != null) session.privacyScreen.unlockNotice = false;
                        dismissPrivacyUnlockDialog();
                    });
            TextView lockBtn = ui.glassButton(L10n.tr("锁定"), Color.WHITE, ui.primaryFill, Color.TRANSPARENT, () -> {
                if (session != null) session.lockPrivacy();
            });
            lockBtn.setTag("lock_btn");
            dialog.footerRow(ackBtn, lockBtn);
            dialog.setOnDismiss(() -> {
                if (privacyUnlockDialog == dialog) privacyUnlockDialog = null;
            });
            privacyUnlockDialog = dialog;
            try {
                dialog.show();
            } catch (android.view.WindowManager.BadTokenException | IllegalStateException ignored) {
                privacyUnlockDialog = null;
                return;
            }
        }
        String feedback = session.privacyScreen.feedback(android.os.SystemClock.elapsedRealtime());
        privacyUnlockDialog.setMessage(L10n.tr("被控端已通过组合键解除隐私屏。点击“锁定”将重新开启隐私屏，并禁止本机使用组合键解锁。")
            + (feedback.isEmpty() ? "" : "\n\n" + feedback));
        View decor = privacyUnlockDialog.getDecorView();
        View lockView = decor == null ? null : decor.findViewWithTag("lock_btn");
        if (lockView != null) {
            boolean enabled = !session.isViewOnly() && session.privacyScreen.canLock(android.os.SystemClock.elapsedRealtime());
            lockView.setEnabled(enabled);
            lockView.setAlpha(enabled ? 1f : 0.45f);
        }
    }
    @Override public void videoSize(int width, int height) {
        videoWidth = width;
        videoHeight = height;
        if (video != null) video.videoSize(width, height,
                session != null && session.frameDisplay == selectedDisplay ? selectedDisplay : -1);
        if (controls != null) controls.videoSize(width, height);
        pictureInPicture.videoSize(width, height);
        updatePictureInPicture();
    }
    @Override public void clipboard(String value) {
        remoteClipboard = value;
        if (session != null) {
            session.setHostClipboardSnapshot(value);
            session.clipboardSync.receive(value);
        }
    }
    @Override public void statistics(RemoteNetworkStatistics.Snapshot value){if(controls!=null)controls.statistics(value);if(value.fps>0)capturePreviewIfNeeded();}
    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        // Position-class touchpad wheels follow keyboard focus. Give local controls first refusal.
        if (resumed && "session".equals(page) && video != null && controls != null && controls.acceptsTouchpadScroll()
                && video.forwardRawTouchpadScroll(event)) return true;
        return super.onGenericMotionEvent(event);
    }

    private boolean acceptsRemoteKeys() {
        return foreground && resumed && ready && session != null && !session.isClosed() &&
                !session.isViewOnly() && "session".equals(page) && !pictureInPictureUi &&
                !isInPictureInPictureMode() && privacyUnlockDialog == null && windowsUnlockDialog == null && hasWindowFocus();
    }

    private void syncKeyboardCapture() {
        if (Build.VERSION.SDK_INT < 36 || Build.VERSION.SDK_INT_FULL < Build.VERSION_CODES_FULL.BAKLAVA_1) return;
        View focus = getCurrentFocus();
        boolean capture = acceptsRemoteKeys() && "windows".equals(hostPlatform) &&
                controls != null && !controls.menuOpen() &&
                (!(focus instanceof EditText) || focus instanceof RemoteKeyboardInput);
        if (keyboardCaptureRequested == capture) return;
        keyboardCaptureRequested = capture;
        if (!capture) releaseKeys();
        Window window = getWindow();
        WindowManager.LayoutParams attrs = window.getAttributes();
        attrs.setKeyboardCaptureEnabled(capture);
        window.setAttributes(attrs);
    }

    private boolean useLayoutText() {
        return session != null && session.supportsTextInput() && controls != null && !controls.gameModeActive();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return forwardRemoteKey(event, false) || super.dispatchKeyEvent(event);
    }

    private boolean forwardRemoteKey(KeyEvent event, boolean preIme) {
        int keyCode = event.getKeyCode(), deviceId = event.getDeviceId();
        if (preIme && keyCode == KeyEvent.KEYCODE_BACK) return false;
        if (privacyUnlockDialog != null) return false;
        if (video != null && video.isViewOnly() && keyCode != KeyEvent.KEYCODE_BACK) return false;
        if (event.getAction() == KeyEvent.ACTION_UP) {
            // Release the original route even if the modifier state or focused view changed.
            if (keyCode == KeyEvent.KEYCODE_BACK && !RemotePhysicalKeyboard.isEscBack(event) &&
                    video != null && video.mouseInput.backButtonUp(deviceId)) return true;
            return physicalKeyboard.up(deviceId, keyCode);
        }
        View focus = getCurrentFocus();
        boolean nonSessionEditor = focus instanceof EditText && !(focus instanceof RemoteKeyboardInput);
        boolean activeRemoteEditor = focus instanceof RemoteKeyboardInput
                && ((RemoteKeyboardInput) focus).isAcceptingInput();
        if (acceptsRemoteKeys() && (controls == null || !controls.menuOpen())
                && !nonSessionEditor && !activeRemoteEditor) {
            String directUnicode = RemoteKeyboardInput.extractDirectUnicodeText(event);
            if (directUnicode != null) {
                sendText(directUnicode);
                return true;
            }
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN || !acceptsRemoteKeys() ||
                (controls != null && controls.menuOpen())) {
            return false;
        }
        InputDevice device = event.getDevice();
        boolean hardware = device != null && !device.isVirtual() && (event.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) == 0
                && event.isFromSource(InputDevice.SOURCE_KEYBOARD);
        if (preIme && !hardware) return false;
        if (hardware && (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
                && event.hasModifiers(KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON)
                && event.getRepeatCount() == 0 && controls != null && controls.toggleMouseCapture()) {
            physicalKeyboard.consumeLocally(event);
            return true;
        }
        boolean remoteEditor = focus instanceof RemoteKeyboardInput;
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (controls == null || controls.menuOpen() || (focus instanceof EditText && !remoteEditor))
                return false;
            if (video != null && controls.acceptsRemappedMouseButton() &&
                    RemoteMouseInput.isRightButtonBack(event, mouseBackAsRightClick)) {
                video.mouseInput.backButtonDown(deviceId, event.getRepeatCount());
                return true;
            }
            if (!RemotePhysicalKeyboard.isEscBack(event)) return false;
        }
        boolean shortcut = event.isCtrlPressed() || event.isAltPressed() || event.isMetaPressed() ||
                (hardware && physicalKeyboard.hasShortcutModifier());
        int vk = KeyMap.windowsCode(keyCode);
        boolean custom = hardware && mappingEnabled();
        boolean mapped = custom && (mappedKeys.contains(vk) || mappedShortcuts.stream().anyMatch(physicalKeyboard::isHeld) ||
                mappedKeys.contains(vk | (KeyboardMappingDialog.modifiers(event) << 16)));
        boolean layoutText = hardware && !mapped && useLayoutText();
        if (layoutText && physicalKeyboard.layoutChord(event)) shortcut = false;
        final boolean forwardShortcut = shortcut;
        boolean preferImeKeys = session != null && session.prefersImeKeys();
        boolean swap = hardware && !custom && controls != null && controls.swapMacCtrlCmd();
        boolean forwarded = physicalKeyboard.down(event, hardware, layoutText, preferImeKeys, swap, mapped, code -> {
            if (!(focus instanceof EditText)) return hardware || forwardShortcut;
            if (!remoteEditor) return false;
            RemoteKeyboardInput input = (RemoteKeyboardInput) focus;
            if (!input.isAcceptingInput()) return true;
            if (forwardShortcut) return true;
            if (!hardware && input.hasPendingComposition()) return false;
            boolean forward = mapped || (hardware && preferImeKeys) ||
                    code == 17 || code == 18 || code == 91 || code == 27 ||
                    (hardware && (code == 9 || (code >= 33 && code <= 40))) ||
                    code == 45 || code == 46 || (code >= 112 && code <= 123);
            return forward && input.prepareRemoteKey();
        });
        if (!forwarded) return false;
        if (remoteEditor && controls != null) controls.resetKeyboardContext();
        return true;
    }

    private void releaseKeys() {
        physicalKeyboard.releaseAll();
        if (keymapOverlay != null) keymapOverlay.releaseAllInputs();
        if (controls != null) controls.releaseTransientInputs();
    }
    private void navigateBack(){if(backAction==null)return;navigatingBack=true;try{backAction.run();}finally{navigatingBack=false;}}
    private boolean isAndroidTv() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK)
                == Configuration.UI_MODE_TYPE_TELEVISION;
    }
    private void back() {
        // 先关闭抽屉/键盘/键位编辑器/文件面板或释放鼠标捕获；Android TV 无面板打开时弹出控制菜单
        if (controls != null && (controls.handleBack() || controls.dismissPanelOnBack())) return;
        if (session != null && ready && isAndroidTv() && !pictureInPictureUi && !isInPictureInPictureMode()) {
            if (controls != null) controls.showControlsMenu();
            return;
        }
        pageHost.finish();
        if (session != null) {
            if (ready) confirmDisconnect();
            else end("");
        } else if (backAction != null) {
            navigateBack();
        } else {
            finish();
        }
    }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        updateClipboardFocus();
        syncKeyboardCapture();
        if (focus) {
            applySystemBars();
        } else {
            releaseKeys();
            if (video != null) video.releaseMouse();
        }
    }
    @Override public void onMultiWindowModeChanged(boolean multiWindow, Configuration config) {
        super.onMultiWindowModeChanged(multiWindow, config);
        if (multiWindow) releaseKeys();
        applySystemBars();
        updateWindowOrientation();
        syncKeymapOverlay();
    }
    private boolean isKeymapOverlaySuppressedByWindow() {
        if (isInMultiWindowMode() || isInPictureInPictureMode() || pictureInPictureUi) return true;
        // Some vendor "small window" implementations do not report multi-window mode;
        // fall back to the compact window size so floating buttons never overlap.
        Configuration config = getResources().getConfiguration();
        return Math.min(config.screenWidthDp, config.screenHeightDp) < 300;
    }
    private void syncKeymapOverlay() {
        if (keymapStore != null) localKeymapRevision = keymapStore.revision();
        if (keymapOverlay == null) return;
        boolean suppressed = isKeymapOverlaySuppressedByWindow()
                || (controls != null && controls.isOverlayBlockingKeymap());
        keymapOverlay.sync(suppressed);
    }
    private void updateWindowOrientation() {
        if (!page.equals("session")) updateHomeOrientation();
        else if (!isInPictureInPictureMode()) applySessionOrientation();
    }
    // The manifest keeps key dispatch enabled so hardware Back events retain their source.
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("GestureBackNavigation") @Override public void onBackPressed(){back();}
    @Override public void onConfigurationChanged(Configuration config){
        super.onConfigurationChanged(config);
        // 会话结束后再应用新主题，避免系统切换外观时重建视频窗口。
        if(session==null&&themeChanged()){recreateForTheme();return;}
        releaseKeys();
        updateWindowOrientation();
        sizePasswordDialog();
        if(privacyDialog instanceof PrivacyConsentDialog)((PrivacyConsentDialog)privacyDialog).updateSize();
        if(controls!=null&&!pictureInPictureUi)controls.post(controls::constrainPanels);
        if(video!=null)video.post(this::updatePictureInPicture);
        mainHandler.post(this::syncKeymapOverlay);
    }
    private boolean supportsPictureInPicture(){return getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE);}
    private boolean canUsePictureInPicture(){
        if(!preferences.getBoolean(AUTO_PICTURE_IN_PICTURE, true) || !supportsPictureInPicture())return false;
        android.app.AppOpsManager ops=getSystemService(android.app.AppOpsManager.class);
        int mode=ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_PICTURE_IN_PICTURE,android.os.Process.myUid(),getPackageName());
        return mode==android.app.AppOpsManager.MODE_ALLOWED||mode==android.app.AppOpsManager.MODE_DEFAULT;
    }
    private void captureBackgroundSession(){
        BackgroundSession retained=backgroundSession;if(retained==null)return;
        retained.identity=localIdentity;retained.signalState=signalState;retained.platform=hostPlatform;retained.displays=displays;
        retained.selectedDisplay=selectedDisplay;retained.remoteServiceAvailable=remoteServiceAvailable;
        retained.clipboard=remoteClipboard;retained.videoSettings=videoSettings;retained.displayResolutions=displayResolutions;
        retained.width=videoWidth;retained.height=videoHeight;
        retained.autoLandscape=remoteOrientation.autoLandscape();
        retained.orientationMode=remoteOrientation.mode();
        retained.viewOnly=video!=null&&video.isViewOnly();
    }
    private boolean prepareBackgroundSession(boolean inform){
        if(!ready||session==null||session.isClosed()||isFinishing()||!hasNetworkConsent())return false;
        if(backgroundSession!=null&&!backgroundSession.ended)return RemoteSessionService.current()==backgroundSession;
        BackgroundSession retained=new BackgroundSession(this,session,host,port,connectedRemote);
        backgroundSession=retained;captureBackgroundSession();retained.attach(this);session.setListener(retained);
        if(!RemoteSessionService.retain(this,retained)){
            session.setListener(this);retained.detach(this);backgroundSession=null;
            if(inform)toast(L10n.tr("后台保活未能启动，请保持应用在前台"));return false;
        }
        if(inform){
            toast(L10n.tr("已启用后台保活，可从连接通知返回或断开"));
            requestBackgroundNotifications();
        }
        return true;
    }
    private void requestBackgroundNotifications(){
        if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED&&!preferences.getBoolean("notificationPermissionAsked",false)){
            preferences.edit().putBoolean("notificationPermissionAsked",true).apply();
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},43);
        }
    }
    private boolean restoreBackgroundSession(){
        BackgroundSession retained=backgroundSession!=null?backgroundSession:RemoteSessionService.current();
        if(retained==null)return false;
        if(retained.ended||retained.session.isClosed()||!hasNetworkConsent()||!host.equals(retained.host)||port!=retained.port){
            retained.detach(this);retained.finish(L10n.tr("后台连接已结束，请重新连接"));backgroundSession=null;
            if(session==retained.session)end(retained.endReason);return false;
        }
        boolean rebuild=session!=retained.session||video==null||!page.equals("session");
        backgroundSession=retained;session=retained.session;
        if(retained.signaling!=null){
            signaling=retained.signaling;retained.signaling=null;signaling.setListener(this);
            signalingServer=serverKey();localIdentity=retained.identity;signalState=retained.signalState;
        }
        connectedRemote=retained.remote;
        sessionDefaults = defaultsForDevice(connectedRemote);
        hostPlatform=retained.platform;loadKeyboardMapping();displays=retained.displays;selectedDisplay=retained.selectedDisplay;
        remoteServiceAvailable=retained.remoteServiceAvailable;remoteClipboard=retained.clipboard;
        videoSettings=retained.videoSettings;displayResolutions=retained.displayResolutions;ready=true;retained.attach(this);
        if(rebuild)sessionScreen(retained.autoLandscape,retained.orientationMode,retained.viewOnly);
        if(videoSettings.supported && videoSettings.requestId == 0) updateVideoSettings(videoSettings.selection, 0);
        if(retained.width>0&&retained.height>0)videoSize(retained.width,retained.height);
        if(controls!=null){controls.setHostPlatform(hostPlatform);controls.setMuted(session.isMuted());controls.videoSettings(videoSettings);controls.displayResolutions(displayResolutions,selectedDisplay);}
        if(keymapOverlay!=null)keymapOverlay.setPlatform(hostPlatform);
        filesChanged("");
        retained.setBackground(false);signaling(signalState,localIdentity);
        return true;
    }
    private android.app.PictureInPictureParams pictureInPictureParams(){
        Rect source = video==null||pictureInPictureUi||isInPictureInPictureMode()?null:video.pictureInPictureBounds();
        return pictureInPicture.parameters(source, canUsePictureInPicture());
    }
    private void updatePictureInPicture(){
        if(!supportsPictureInPicture()||isDestroyed())return;
        try{setPictureInPictureParams(pictureInPictureParams());}
        catch(IllegalArgumentException|IllegalStateException error){android.util.Log.w("CrossDesk","Picture in Picture parameters unavailable",error);}
    }
    private void enterRemotePictureInPicture(){
        if(isInPictureInPictureMode())return;
        if(!canUsePictureInPicture()){
            prepareBackgroundSession(false);return;
        }
        if(!pictureInPicture.canEnter()||session==null||session.isClosed()||isFinishing())return;
        android.app.PictureInPictureParams params=pictureInPictureParams();
        setPictureInPictureUi(true);
        boolean entered=false;
        try{entered=enterPictureInPictureMode(params);}
        catch(IllegalArgumentException|IllegalStateException error){android.util.Log.w("CrossDesk","Picture in Picture could not start",error);}
        if(!entered){setPictureInPictureUi(false);prepareBackgroundSession(false);}
    }
    private void setPictureInPictureUi(boolean value){
        pictureInPictureUi=value;
        updateClipboardFocus();
        if (value) dismissWindowsUnlock();
        if (session != null) session.setUnlockForeground(!value && foreground && resumed);
        if (value && session != null) session.stopMicrophone();
        syncKeyboardCapture();
        if(value){releaseKeys();hideKeyboard();pageHost.finish();if(disconnectDialog!=null)disconnectDialog.dismiss();if(remoteUpdateDialog!=null)remoteUpdateDialog.dismiss();}
        if(controls!=null)controls.setPictureInPicture(value);
        if(video!=null)video.setPictureInPicture(value);
        if(safeArea!=null)safeArea.requestApplyInsets();
    }
    @Override protected void onUserLeaveHint(){
        super.onUserLeaveHint();
        if(documentSession!=null)return;
        if(!canUsePictureInPicture()||!pictureInPicture.canEnter())prepareBackgroundSession(false);
        else if(android.os.Build.VERSION.SDK_INT<31)enterRemotePictureInPicture();
    }
    @Override public void onPictureInPictureModeChanged(boolean active,Configuration config){
        super.onPictureInPictureModeChanged(active,config);
        if(active){enteredPictureInPicture=true;markSignalingBackgrounded();}
        else if(resumed)verifySignaling();
        setPictureInPictureUi(active);
        if(!active&&video!=null)video.post(this::updatePictureInPicture);
    }
    @android.annotation.TargetApi(31)
    @Override public void onPictureInPictureUiStateChanged(android.app.PictureInPictureUiState state){
        super.onPictureInPictureUiStateChanged(state);
        if(android.os.Build.VERSION.SDK_INT>=35&&isTransitioningToPip(state))setPictureInPictureUi(true);
    }
    @android.annotation.TargetApi(31)
    private static boolean isTransitioningToPip(android.app.PictureInPictureUiState state){
        try{return Boolean.TRUE.equals(android.app.PictureInPictureUiState.class.getMethod("isTransitioningToPip").invoke(state));}
        catch(ReflectiveOperationException ignored){return false;}
    }
    @Override protected void onResume(){super.onResume();resumed=true;verifySignaling();privacyChanged();if(!isInPictureInPictureMode())enteredPictureInPicture=false;setPictureInPictureUi(isInPictureInPictureMode());updatePictureInPicture();if(ready&&!canUsePictureInPicture())prepareBackgroundSession(true);if(backgroundSession!=null)requestBackgroundNotifications();}
    // onStart marks a new visit; focus/resume callbacks must not reopen a refused notice.
    @Override protected void onPause(){resumed=false;if(session!=null)session.cancelTextFocus();updateClipboardFocus();dismissWindowsUnlock();if(session!=null)session.setUnlockForeground(false);syncKeyboardCapture();releaseKeys();if(controls!=null){controls.cancelMouseInput();controls.releaseTransientInputs();}if(video!=null)video.releaseMouse();super.onPause();}
    @Override protected void onStart(){super.onStart();foreground=true;restoreBackgroundSession();appUpdates.setEnabled(hasNetworkConsent());if(!skipThemeConsent&&!hasNetworkConsent())consent(this::renderSignaling);skipThemeConsent=false;ensureSignaling();if(hasNetworkConsent()&&lanDiscovery!=null&&"home".equals(page)&&session==null)lanDiscovery.start();showConnectionMessage();}
    @Override protected void onStop(){mainHandler.removeCallbacks(lanRecentRefreshRunnable);if(lanDiscovery!=null)lanDiscovery.stop();if(wakeDialog!=null)wakeDialog.dismiss();if(session!=null)session.stopMicrophone();dismissPrivacyUnlockDialog();if(controls!=null)controls.closeKeyboard();foreground=false;appUpdateInstaller.stop();appUpdates.setEnabled(false);if(privacyDialog!=null)privacyDialog.dismiss();pageHost.finish();
        markSignalingBackgrounded();
        if(connectionDialog!=null)connectionDialog.dismiss();
        // Closing native PiP is an explicit end, not a request for invisible
        // fallback. An unavailable/failed PiP can hand its live session off.
        if(!isFinishing()&&!enteredPictureInPicture&&ready&&(backgroundSession!=null||documentSession==null)&&prepareBackgroundSession(false)){
            if (controls != null) controls.closeFileBrowser();
            captureBackgroundSession();backgroundSession.detach(this);backgroundSession.setBackground(true);
            backgroundSession.signaling=signaling;
            if(signaling!=null){signaling.setListener(backgroundSession);signaling=null;}
            mainHandler.removeCallbacks(presenceTick);recentPresence.setConnected(false,android.os.SystemClock.elapsedRealtime());announcementInbox.setConnected(false);
            cancelDisplayResolutionTimeout();if(displayResolutions.pending)displayResolutions.expire(displayResolutions.requested.id);
            cancelVideoSettingsTimeout();if(videoSettings.pending)videoSettings.expire(videoSettings.requestId);
            resetRemoteVersionCheck();if(disconnectDialog!=null)disconnectDialog.dismiss();
        }else if(documentSession==null||documentSession!=session||isFinishing()){if(session!=null)end(isFinishing()?"":L10n.tr("远程窗口已关闭，或后台保活未能启动，会话已结束"));stopSignaling();}
        super.onStop();}
    @Override protected void onDestroy(){
        if(lanDiscovery!=null)lanDiscovery.stop();
        appUpdateInstaller.close();
        if (clipboardDialog != null) clipboardDialog.dismiss();
        if (Build.VERSION.SDK_INT>=35) unregisterReceiver(systemAppearance);
        releaseKeys();
        clearKeymapVaultRequests();
        getSystemService(InputManager.class).unregisterInputDeviceListener(inputDevices);
        getSystemService(android.net.ConnectivityManager.class).unregisterNetworkCallback(signalingNetwork);dismissPrivacyUnlockDialog();mainHandler.removeCallbacks(documentTimeout);documentSession=null;documentToSave=null;appUpdates.setEnabled(false);pageHost.finish();resetRemoteVersionCheck();cancelVideoSettingsTimeout();cancelDisplayResolutionTimeout();previews.removeListener(previewChanged);if(privacyDialog!=null)privacyDialog.dismiss();if(previewDialog!=null)previewDialog.dismiss();announcementInbox.close();if(disconnectDialog!=null)disconnectDialog.dismiss();if(passwordDialog!=null)passwordDialog.dismiss();if(progressDialog!=null)progressDialog.dismiss();
        if(connectionDialog!=null)connectionDialog.dismiss();
        boolean retained=!isFinishing()&&backgroundSession!=null&&!backgroundSession.ended&&RemoteSessionService.current()==backgroundSession;
        if(backgroundSession!=null){
            backgroundSession.detach(this);
            if(!retained)backgroundSession.finish("");
        }
        if(!retained){if(session!=null)session.close();stopSignaling();}else{mainHandler.removeCallbacks(presenceTick);session=signaling=null;}
        super.onDestroy();}
}
