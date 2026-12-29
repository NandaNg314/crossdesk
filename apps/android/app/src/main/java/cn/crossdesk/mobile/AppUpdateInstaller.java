package cn.crossdesk.mobile;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;

/** Downloads Android releases and hands verified APKs to the system installer. */
final class AppUpdateInstaller {
    enum Status { IDLE, DOWNLOADING, INSTALLING, DOWNLOAD_FAILED, INVALID_PACKAGE, INSTALL_FAILED }

    private static final int INSTALL_RESULT = 803;
    private static final Executor WORKER = Executors.newSingleThreadExecutor(
            work -> new Thread(work, "CrossDesk Android update"));

    private final Activity activity;
    private final PackageManager packages;
    private final PackageInstaller installer;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final File apk;
    private final Runnable changed;
    private Download download;
    private PendingIntent result;
    private int installSession = -1;
    private boolean confirmationOpened;
    Status status = Status.IDLE;
    int progress;

    AppUpdateInstaller(Activity activity, Runnable changed) {
        this.activity = activity;
        this.changed = changed;
        packages = activity.getPackageManager();
        installer = packages.getPackageInstaller();
        apk = new File(activity.getCacheDir(), "crossdesk-update.apk");
    }

    void start(AppUpdatePackage release) {
        if (release == null || download != null || installSession != -1) return;
        if (!packages.canRequestPackageInstalls()) {
            try {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", activity.getPackageName(), null)));
                HudToast.show(activity, L10n.tr("请允许 CrossDesk 安装未知应用，然后返回重试。"));
            } catch (ActivityNotFoundException | SecurityException error) {
                setStatus(Status.INSTALL_FAILED);
            }
            return;
        }
        progress = 0;
        download = new Download(release);
        WORKER.execute(download);
        setStatus(Status.DOWNLOADING);
    }

    void cancelDownload() {
        if (download == null) return;
        download.cancelled = true;
        download = null;
        setStatus(Status.IDLE);
    }

    void resetFailure() {
        if (status == Status.DOWNLOAD_FAILED || status == Status.INVALID_PACKAGE || status == Status.INSTALL_FAILED) {
            setStatus(Status.IDLE);
        }
    }

    void stop() {
        cancelDownload();
        if (installSession != -1 && !confirmationOpened) finishInstall(Status.IDLE, true);
    }

    void close() {
        stop();
        if (result != null) result.cancel();
    }

    @SuppressWarnings("deprecation")
    boolean onActivityResult(int request, Intent data) {
        if (request != INSTALL_RESULT) return false;
        if (data == null || installSession == -1
                || data.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != installSession) return true;
        int code = data.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirmation = data.getParcelableExtra(Intent.EXTRA_INTENT);
            try {
                if (confirmation == null) finishInstall(Status.INSTALL_FAILED, true);
                else {
                    activity.startActivity(confirmation);
                    confirmationOpened = true;
                }
            } catch (ActivityNotFoundException | SecurityException error) {
                finishInstall(Status.INSTALL_FAILED, true);
            }
        } else {
            finishInstall(code == PackageInstaller.STATUS_SUCCESS
                    || code == PackageInstaller.STATUS_FAILURE_ABORTED ? Status.IDLE : Status.INSTALL_FAILED, false);
        }
        return true;
    }

    private void finishDownload(Download completed, int session, Status failure) {
        if (download != completed) {
            if (session != -1) abandon(session);
            return;
        }
        download = null;
        if (session == -1) {
            setStatus(failure);
            return;
        }
        installSession = session;
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        // Bind the result to this activity, including the system confirmation intent.
        try (PackageInstaller.Session staged = installer.openSession(session)) {
            result = activity.createPendingResult(INSTALL_RESULT, new Intent(), flags | PendingIntent.FLAG_CANCEL_CURRENT);
            if (result == null) throw new IOException("No install result callback");
            staged.commit(result.getIntentSender());
            setStatus(Status.INSTALLING);
        } catch (IOException | RuntimeException error) {
            finishInstall(Status.INSTALL_FAILED, true);
        }
    }

    private void finishInstall(Status next, boolean discard) {
        if (discard) abandon(installSession);
        if (result != null) result.cancel();
        result = null;
        installSession = -1;
        confirmationOpened = false;
        setStatus(next);
    }

    private void abandon(int session) {
        try { installer.abandonSession(session); }
        catch (SecurityException ignored) { /* Android may have already removed the session. */ }
    }

    private void setStatus(Status next) {
        status = next;
        changed.run();
    }

    private final class Download implements Runnable {
        private final AppUpdatePackage release;
        private volatile boolean cancelled;

        Download(AppUpdatePackage release) { this.release = release; }

        @Override public void run() {
            int session = -1;
            Status failure = Status.DOWNLOAD_FAILED;
            try {
                if (cancelled) return;
                boolean digestMatches = fetch();
                if (cancelled) return;
                failure = Status.INVALID_PACKAGE;
                if (!digestMatches) {
                    android.util.Log.w("CrossDesk",
                            "Android update rejected: size or SHA-256 digest mismatch for v" + release.version());
                    return;
                }
                if (!isSignedUpgrade(packages, activity.getPackageName(), apk, release.version())) return;
                if (cancelled) return;
                failure = Status.INSTALL_FAILED;
                session = stage();
            } catch (Exception error) {
                android.util.Log.w("CrossDesk", "Android update failed at " + failure, error);
            } finally {
                apk.delete();
                int staged = session;
                Status lastFailure = failure;
                main.post(() -> finishDownload(this, staged, lastFailure));
            }
        }

        private boolean fetch() throws Exception {
            String target = release.url();
            if (target == null || !target.startsWith("https://")) {
                throw new IOException("Invalid update URL");
            }
            HttpsURLConnection connection = null;
            try {
                for (int redirect = 0; ; ++redirect) {
                    if (cancelled) return false;
                    URL currentUrl = new URL(target);
                    if (!"https".equalsIgnoreCase(currentUrl.getProtocol())) {
                        throw new IOException("Non-HTTPS update URL");
                    }
                    connection = (HttpsURLConnection) currentUrl.openConnection();
                    connection.setConnectTimeout(5000);
                    connection.setReadTimeout(10000);
                    connection.setUseCaches(false);
                    connection.setInstanceFollowRedirects(false);
                    int response = connection.getResponseCode();
                    if (response == 301 || response == 302 || response == 303
                            || response == 307 || response == 308) {
                        if (redirect >= 5) throw new IOException("Too many update redirects");
                        String location = connection.getHeaderField("Location");
                        connection.disconnect();
                        connection = null;
                        if (location == null || location.trim().isEmpty()) {
                            throw new IOException("Missing update redirect location");
                        }
                        URL nextUrl = new URL(currentUrl, location.trim());
                        if (!"https".equalsIgnoreCase(nextUrl.getProtocol())) {
                            throw new IOException("Non-HTTPS update redirect");
                        }
                        target = nextUrl.toString();
                        continue;
                    }
                    if (response != 200) throw new IOException("Unexpected update HTTP status");
                    long length = connection.getContentLengthLong();
                    if (length != -1 && length != release.size()) {
                        android.util.Log.w("CrossDesk",
                                "Android update rejected: contentLength mismatch expectedSize=" + release.size()
                                        + " contentLength=" + length);
                        return false;
                    }
                    MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
                    long received = 0;
                    int previous = 0;
                    try (InputStream input = connection.getInputStream(); OutputStream output = new FileOutputStream(apk)) {
                        byte[] buffer = new byte[65536];
                        int count;
                        while (!cancelled && (count = input.read(buffer)) != -1) {
                            received += count;
                            if (received > release.size()) {
                                android.util.Log.w("CrossDesk",
                                        "Android update rejected: downloaded bytes exceeded expectedSize="
                                                + release.size() + " received=" + received);
                                return false;
                            }
                            output.write(buffer, 0, count);
                            sha256.update(buffer, 0, count);
                            int percent = (int) (100 * received / release.size());
                            if (percent != previous) {
                                previous = percent;
                                main.post(() -> {
                                    if (download != this) return;
                                    progress = percent;
                                    changed.run();
                                });
                            }
                        }
                    }
                    if (cancelled) return false;
                    boolean sizeMatch = received == release.size();
                    boolean digestMatch = sizeMatch && release.matchesDigest(sha256.digest());
                    if (!sizeMatch || !digestMatch) {
                        android.util.Log.w("CrossDesk",
                                "Android update rejected: expectedSize=" + release.size()
                                        + " received=" + received
                                        + " digestMatch=" + digestMatch);
                    }
                    return sizeMatch && digestMatch;
                }
            } finally {
                if (connection != null) connection.disconnect();
            }
        }

        private int stage() throws IOException {
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(activity.getPackageName());
            params.setSize(release.size());
            if (Build.VERSION.SDK_INT >= 31) {
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
            }
            int session = installer.createSession(params);
            try (PackageInstaller.Session target = installer.openSession(session);
                 InputStream input = new FileInputStream(apk);
                 OutputStream output = target.openWrite("base.apk", 0, release.size())) {
                byte[] buffer = new byte[65536];
                int count;
                while (!cancelled && (count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                if (!cancelled) target.fsync(output);
            } catch (IOException | RuntimeException error) {
                abandon(session);
                throw error;
            }
            if (cancelled) {
                abandon(session);
                return -1;
            }
            return session;
        }
    }

    @SuppressWarnings("deprecation")
    static boolean isSignedUpgrade(PackageManager packages, String packageName, File apk, String version)
            throws PackageManager.NameNotFoundException {
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo installed = packages.getPackageInfo(packageName, flags);
        PackageInfo candidate = packages.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        if (candidate == null) {
            android.util.Log.w("CrossDesk", "Android update rejected: failed to parse candidate APK");
            return false;
        }
        if (!packageName.equals(candidate.packageName)) {
            android.util.Log.w("CrossDesk", "Android update rejected: package mismatch expected="
                    + packageName + " actual=" + candidate.packageName);
            return false;
        }
        if (!version.equals(candidate.versionName)) {
            android.util.Log.w("CrossDesk", "Android update rejected: versionName mismatch expected="
                    + version + " actual=" + candidate.versionName);
            return false;
        }
        long installedCode = Build.VERSION.SDK_INT >= 28 ? installed.getLongVersionCode() : installed.versionCode;
        long candidateCode = Build.VERSION.SDK_INT >= 28 ? candidate.getLongVersionCode() : candidate.versionCode;
        if (candidateCode <= installedCode) {
            android.util.Log.w("CrossDesk", "Android update rejected: versionCode downgrade candidateCode="
                    + candidateCode + " installedCode=" + installedCode);
            return false;
        }
        Signature[] current = signers(installed);
        Signature[] update = signers(candidate);
        if (current == null || current.length == 0 || update == null
                || !new HashSet<>(Arrays.asList(current)).equals(new HashSet<>(Arrays.asList(update)))) {
            android.util.Log.w("CrossDesk", "Android update rejected: signing certificate mismatch");
            return false;
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    private static Signature[] signers(PackageInfo info) {
        if (Build.VERSION.SDK_INT < 28) return info.signatures;
        return info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
    }
}
