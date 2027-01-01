package com.cikuya.toolbox;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Controller for the About tab (Bottom Nav #4):
 * simple app summary and self-update checker with optional in-app update
 * notification toggle.
 */
final class AboutTab {
    private static final String PREFS_NAME = "toolbox_prefs";
    private static final String KEY_NOTIFY_UPDATES = "notify_toolbox_updates";
    private static final String REPO_URL = "https://github.com/cikuya007/toolbox";
    private static final String RELEASES_API = "https://api.github.com/repos/cikuya007/toolbox/releases/latest";
    private static final String NOTIF_CHANNEL_ID = "toolbox_updates";
    private static final int NOTIF_ID_UPDATE = 2201;

    private final Activity activity;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private final TextView tvVersionTop;
    private final TextView tvVer;
    private final TextView tvUpdateStatus;
    private final ProgressBar pbUpdate;
    private final CheckBox cbNotify;
    private final Button btnCheck;
    private final Button btnDownload;

    private final String currentVersion;
    private String latestDownloadUrl = REPO_URL + "/releases/latest";
    private String latestVersion = null;
    private File pendingUpdateApk = null;
    private boolean checking = false;
    private boolean downloading = false;

    AboutTab(final Activity activity, View root) {
        this.activity = activity;
        this.currentVersion = getAppVersionName(activity);

        tvVersionTop = root.findViewById(R.id.tv_about_version_top);
        tvVer = root.findViewById(R.id.tv_about_ver);
        TextView tvGithub = root.findViewById(R.id.tv_about_github);
        tvUpdateStatus = root.findViewById(R.id.tv_about_update_status);
        pbUpdate = root.findViewById(R.id.pb_about_update);
        cbNotify = root.findViewById(R.id.cb_about_notify_updates);
        btnCheck = root.findViewById(R.id.btn_about_check_update);
        btnDownload = root.findViewById(R.id.btn_about_download_update);

        tvVersionTop.setText("Toolbox v" + currentVersion);
        tvVer.setText("Version " + currentVersion);

        if (Build.VERSION.SDK_INT >= 21) {
            cbNotify.setButtonTintList(ColorStateList.valueOf(Color.parseColor("#2ECC71")));
        }
        SharedPreferences sp = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean notifyEnabled = sp.getBoolean(KEY_NOTIFY_UPDATES, true);
        cbNotify.setChecked(notifyEnabled);
        cbNotify.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean(KEY_NOTIFY_UPDATES, isChecked)
                        .apply();
                Toast.makeText(activity,
                        isChecked ? "Update notifications enabled" : "Update notifications disabled",
                        Toast.LENGTH_SHORT).show();
            }
        });

        tvGithub.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openUrl(REPO_URL);
            }
        });

        btnCheck.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkForUpdates(false);
            }
        });

        btnDownload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (downloading) return;
                if (pendingUpdateApk != null && pendingUpdateApk.exists()) {
                    installUpdateApk(pendingUpdateApk);
                } else {
                    downloadAndInstallUpdate();
                }
            }
        });
    }

    void checkSilentlyIfEnabled() {
        boolean enabled = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_NOTIFY_UPDATES, true);
        if (enabled) {
            checkForUpdates(true);
        }
    }

    static String fetchLatestReleaseTag(String repoUrl, String userAgent) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(repoUrl + "/releases/latest");
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("HEAD");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", userAgent);
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                if (loc != null) {
                    int idx = loc.indexOf("/releases/tag/");
                    if (idx >= 0) {
                        String t = loc.substring(idx + "/releases/tag/".length());
                        int q = t.indexOf('?');
                        if (q >= 0) t = t.substring(0, q);
                        int h = t.indexOf('#');
                        if (h >= 0) t = t.substring(0, h);
                        t = t.trim();
                        if (!t.isEmpty()) return t;
                    }
                }
            }
            if (code == 404) return null;
            throw new java.io.IOException("HTTP " + code);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    void checkForUpdates(final boolean silent) {
        if (checking || downloading) return;
        checking = true;
        if (!silent) {
            btnCheck.setEnabled(false);
            btnCheck.setText("Checking...");
            tvUpdateStatus.setText("Checking GitHub Releases...");
            tvUpdateStatus.setTextColor(Color.parseColor("#8A909E"));
        }

        executor.execute(new Runnable() {
            @Override
            public void run() {
                String tag = null;
                String dlUrl = REPO_URL + "/releases/latest";
                String err = null;
                try {
                    tag = fetchLatestReleaseTag(REPO_URL, "Toolbox/" + currentVersion);
                    if (tag != null && !tag.isEmpty()) {
                        dlUrl = REPO_URL + "/releases/download/" + tag + "/toolbox.apk";
                    }
                } catch (Throwable t) {
                    err = t.getMessage() != null ? t.getMessage() : "Network error";
                }

                final String fTag = tag;
                final String fUrl = dlUrl;
                final String fErr = err;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        checking = false;
                        btnCheck.setEnabled(true);
                        btnCheck.setText("Check Update");

                        if (fErr != null || fTag == null || fTag.isEmpty()) {
                            if (!silent) {
                                tvUpdateStatus.setText("Unable to check updates (" + (fErr != null ? fErr : "no release") + ")");
                                tvUpdateStatus.setTextColor(Color.parseColor("#F59E0B"));
                            }
                            return;
                        }

                        latestDownloadUrl = fUrl;
                        String remoteVer = fTag.startsWith("v") || fTag.startsWith("V") ? fTag.substring(1) : fTag;
                        boolean hasUpdate = isNewerVersion(remoteVer, currentVersion);
                        if (hasUpdate) {
                            if (!remoteVer.equals(latestVersion)) {
                                pendingUpdateApk = null;
                            }
                            latestVersion = remoteVer;
                            tvUpdateStatus.setText("Update available: v" + remoteVer + " (current v" + currentVersion + ")");
                            tvUpdateStatus.setTextColor(Color.parseColor("#2ECC71"));
                            btnDownload.setText((pendingUpdateApk != null && pendingUpdateApk.exists()) ? "Install Update" : "Update Now");
                            btnDownload.setVisibility(View.VISIBLE);
                            if (silent && cbNotify.isChecked()) {
                                showUpdateNotification(remoteVer);
                                Toast.makeText(activity, "Toolbox update available: v" + remoteVer, Toast.LENGTH_LONG).show();
                            }
                        } else {
                            latestVersion = null;
                            pendingUpdateApk = null;
                            tvUpdateStatus.setText("Up to date (v" + currentVersion + ")");
                            tvUpdateStatus.setTextColor(Color.parseColor("#2ECC71"));
                            pbUpdate.setVisibility(View.GONE);
                            btnDownload.setVisibility(View.GONE);
                        }
                    }
                });
            }
        });
    }

    private void downloadAndInstallUpdate() {
        if (latestDownloadUrl == null || !latestDownloadUrl.toLowerCase(java.util.Locale.US).endsWith(".apk")) {
            openUrl(latestDownloadUrl);
            return;
        }
        downloading = true;
        btnCheck.setEnabled(false);
        btnDownload.setEnabled(false);
        btnDownload.setText("Downloading...");
        pbUpdate.setProgress(0);
        pbUpdate.setVisibility(View.VISIBLE);
        tvUpdateStatus.setText("Connecting to GitHub Releases...");
        tvUpdateStatus.setTextColor(Color.parseColor("#8A909E"));

        final String verLabel = (latestVersion != null && !latestVersion.isEmpty()) ? ("v" + latestVersion) : "update";
        executor.execute(new Runnable() {
            @Override
            public void run() {
                File dir = ApkFileProvider.getApkDir(activity);
                final File partFile = new File(dir, "toolbox_update.apk.part");
                final File outFile = new File(dir, "toolbox_update.apk");
                HttpURLConnection conn = null;
                InputStream in = null;
                FileOutputStream out = null;
                String err = null;

                try {
                    if (partFile.exists()) partFile.delete();
                    conn = openConnectionWithRedirects(latestDownloadUrl);
                    int code = conn.getResponseCode();
                    if (code != 200) {
                        err = "HTTP " + code;
                    } else {
                        long total = conn.getContentLength();
                        in = conn.getInputStream();
                        out = new FileOutputStream(partFile);
                        byte[] buf = new byte[16384];
                        long readTotal = 0;
                        int lastPct = -1;
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                            readTotal += n;
                            if (total > 0) {
                                final int pct = (int) Math.min(100, (readTotal * 100L) / total);
                                if (pct != lastPct) {
                                    lastPct = pct;
                                    mainHandler.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            pbUpdate.setProgress(pct);
                                            tvUpdateStatus.setText("Downloading " + verLabel + "... " + pct + "%");
                                        }
                                    });
                                }
                            }
                        }
                        out.flush();
                        out.close();
                        out = null;
                        if (readTotal < 50 * 1024) {
                            err = "Incomplete download";
                        } else {
                            if (outFile.exists()) outFile.delete();
                            if (!partFile.renameTo(outFile)) {
                                err = "Failed to save APK";
                            }
                        }
                    }
                } catch (Throwable t) {
                    err = t.getMessage() != null ? t.getMessage() : "Download failed";
                } finally {
                    try { if (in != null) in.close(); } catch (Exception ignored) {}
                    try { if (out != null) out.close(); } catch (Exception ignored) {}
                    if (conn != null) conn.disconnect();
                    if (err != null && partFile.exists()) partFile.delete();
                }

                final String fErr = err;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        downloading = false;
                        btnCheck.setEnabled(true);
                        btnDownload.setEnabled(true);
                        if (fErr != null) {
                            pbUpdate.setVisibility(View.GONE);
                            btnDownload.setText("Retry Update");
                            tvUpdateStatus.setText("Download failed: " + fErr);
                            tvUpdateStatus.setTextColor(Color.parseColor("#F59E0B"));
                            Toast.makeText(activity, "Download failed: " + fErr, Toast.LENGTH_SHORT).show();
                            return;
                        }
                        pendingUpdateApk = outFile;
                        pbUpdate.setProgress(100);
                        btnDownload.setText("Install Update");
                        installUpdateApk(outFile);
                    }
                });
            }
        });
    }

    private void installUpdateApk(final File apkFile) {
        final String verLabel = (latestVersion != null && !latestVersion.isEmpty()) ? ("v" + latestVersion) : "update";
        tvUpdateStatus.setText("Preparing installer for " + verLabel + "...");
        tvUpdateStatus.setTextColor(Color.parseColor("#8A909E"));
        btnDownload.setEnabled(false);

        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean useRoot = RootInstaller.checkRootIfAllowed(activity);
                if (useRoot) {
                    String src = RootInstaller.shellQuote(apkFile.getAbsolutePath());
                    String pkg = activity.getPackageName();
                    if (!RootInstaller.isValidPackageName(pkg)) {
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                btnDownload.setEnabled(true);
                                btnDownload.setText("Install Update");
                                launchManualInstaller(apkFile);
                            }
                        });
                        return;
                    }
                    // Stage APK and installer script inside a root-owned 0700 temp directory
                    // created via mktemp to avoid predictable world-writable paths / TOCTOU.
                    String runCmd = "umask 077 && D=$(mktemp -d /data/local/tmp/toolbox_upd.XXXXXX) && "
                            + "[ ! -L \"$D\" ] && chmod 700 \"$D\" && "
                            + "APK=\"$D/update.apk\" && SH=\"$D/update.sh\" && "
                            + "cp " + src + " \"$APK\" && chmod 600 \"$APK\" && "
                            + "SIZE=$(wc -c < \"$APK\") && "
                            + "printf '#!/system/bin/sh\\nsleep 1\\npm install -r -S %s < %s && am start -n %s/.MainActivity\\nrm -rf %s\\n' "
                            + "\"$SIZE\" \"'$APK'\" " + RootInstaller.shellQuote(pkg) + " \"'$D'\" > \"$SH\" && "
                            + "chmod 700 \"$SH\" && "
                            + "if command -v setsid >/dev/null 2>&1; then setsid sh \"$SH\" </dev/null >/dev/null 2>&1 & "
                            + "elif command -v nohup >/dev/null 2>&1; then nohup sh \"$SH\" </dev/null >/dev/null 2>&1 & "
                            + "else sh \"$SH\" </dev/null >/dev/null 2>&1 & fi";
                    final RootInstaller.InstallResult res = RootInstaller.runShell(runCmd);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (res.success) {
                                tvUpdateStatus.setText("Installing " + verLabel + "... Toolbox will restart.");
                                tvUpdateStatus.setTextColor(Color.parseColor("#2ECC71"));
                                btnDownload.setText("Installing...");
                                Toast.makeText(activity, "Installing " + verLabel + "...", Toast.LENGTH_LONG).show();
                            } else {
                                btnDownload.setEnabled(true);
                                btnDownload.setText("Install Update");
                                launchManualInstaller(apkFile);
                            }
                        }
                    });
                } else {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            btnDownload.setEnabled(true);
                            btnDownload.setText("Install Update");
                            launchManualInstaller(apkFile);
                        }
                    });
                }
            }
        });
    }

    private void launchManualInstaller(File apkFile) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            tvUpdateStatus.setText("Allow \"Install unknown apps\", then tap Install Update");
            tvUpdateStatus.setTextColor(Color.parseColor("#F59E0B"));
            Toast.makeText(activity, "Allow \"Install unknown apps\" and tap Install Update", Toast.LENGTH_LONG).show();
            try {
                Intent permIntent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(permIntent);
            } catch (Exception ignored) {
            }
            return;
        }
        try {
            Uri uri = ApkFileProvider.getUriForFile(apkFile);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
            tvUpdateStatus.setText("Installer opened. Tap Update to finish.");
            tvUpdateStatus.setTextColor(Color.parseColor("#2ECC71"));
        } catch (Exception e) {
            tvUpdateStatus.setText("Failed to open installer");
            tvUpdateStatus.setTextColor(Color.parseColor("#F59E0B"));
            Toast.makeText(activity, "Failed to open installer: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private static boolean isAllowedDownloadUrl(URL u) {
        if (!"https".equalsIgnoreCase(u.getProtocol())) return false;
        String h = u.getHost();
        if (h == null) return false;
        String low = h.toLowerCase(java.util.Locale.US);
        return low.equals("github.com")
                || low.equals("api.github.com")
                || low.equals("objects.githubusercontent.com")
                || low.endsWith(".githubusercontent.com");
    }

    private HttpURLConnection openConnectionWithRedirects(String urlStr) throws Exception {
        String current = urlStr;
        for (int i = 0; i < 6; i++) {
            URL target = new URL(current);
            if (!isAllowedDownloadUrl(target)) {
                throw new Exception("Blocked untrusted download URL");
            }
            HttpURLConnection conn = (HttpURLConnection) target.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", "Toolbox/" + currentVersion);
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) throw new Exception("Invalid redirect");
                current = new URL(target, loc).toString();
                continue;
            }
            return conn;
        }
        throw new Exception("Too many redirects");
    }

    private void showUpdateNotification(String remoteVer) {
        try {
            NotificationManager nm = (NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        NOTIF_CHANNEL_ID, "Toolbox Updates", NotificationManager.IMPORTANCE_DEFAULT);
                nm.createNotificationChannel(ch);
            }
            Intent openIntent = new Intent(activity, MainActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int pFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) pFlags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(activity, NOTIF_ID_UPDATE, openIntent, pFlags);

            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(activity, NOTIF_CHANNEL_ID)
                    : new Notification.Builder(activity);
            b.setSmallIcon(R.drawable.ic_stat_service_notification_icon)
                    .setContentTitle("Toolbox Update Available")
                    .setContentText("Version v" + remoteVer + " is ready on GitHub")
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            nm.notify(NOTIF_ID_UPDATE, b.build());
        } catch (Throwable ignored) {
        }
    }

    private void openUrl(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            activity.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(activity, "No browser available", Toast.LENGTH_SHORT).show();
        }
    }

    private static String getAppVersionName(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (pi.versionName != null && !pi.versionName.isEmpty()) return pi.versionName;
        } catch (Exception ignored) {
        }
        return "1.0.0";
    }

    private static boolean isNewerVersion(String remote, String local) {
        String[] r = remote.split("\\.");
        String[] l = local.split("\\.");
        int len = Math.max(r.length, l.length);
        for (int i = 0; i < len; i++) {
            int rv = (i < r.length) ? parsePart(r[i]) : 0;
            int lv = (i < l.length) ? parsePart(l[i]) : 0;
            if (rv != lv) return rv > lv;
        }
        return false;
    }

    private static int parsePart(String s) {
        String digits = s.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 0;
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    void destroy() {
        executor.shutdownNow();
    }
}
