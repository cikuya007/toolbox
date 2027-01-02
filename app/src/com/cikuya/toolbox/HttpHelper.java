package com.cikuya.toolbox;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared GitHub release lookup, hardened HTTPS redirect handling,
 * semver comparison, and manual APK installer launch helpers.
 */
final class HttpHelper {
    static final long MAX_APK_BYTES = 200L * 1024L * 1024L;
    private static final String ALLOWED_REPO_PREFIX = "https://github.com/cikuya007/";
    private static final Pattern TAG_PATTERN =
            Pattern.compile("^[vV]?[0-9]+(\\.[0-9]+){1,3}(-[A-Za-z0-9]+(\\.[A-Za-z0-9]+)*)?$");

    enum InstallerResult {
        OPENED,
        NEED_PERMISSION,
        FAILED
    }

    private HttpHelper() {
    }

    static String fetchLatestReleaseTag(String repoUrl, String userAgent) throws Exception {
        if (repoUrl == null || !repoUrl.startsWith(ALLOWED_REPO_PREFIX)) {
            throw new IOException("Blocked untrusted repository URL");
        }
        String normalizedRepo = repoUrl.endsWith("/") ? repoUrl.substring(0, repoUrl.length() - 1) : repoUrl;
        HttpURLConnection conn = null;
        try {
            URL url = new URL(normalizedRepo + "/releases/latest");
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
                    String resolved = new URL(url, loc).toString();
                    String expectedPrefix = normalizedRepo + "/releases/tag/";
                    if (resolved.startsWith(expectedPrefix)) {
                        String t = resolved.substring(expectedPrefix.length());
                        int q = t.indexOf('?');
                        if (q >= 0) t = t.substring(0, q);
                        int h = t.indexOf('#');
                        if (h >= 0) t = t.substring(0, h);
                        int s = t.indexOf('/');
                        if (s >= 0) t = t.substring(0, s);
                        t = t.trim();
                        if (!t.isEmpty() && !t.contains("..") && TAG_PATTERN.matcher(t).matches()) {
                            return t;
                        }
                    }
                }
            }
            if (code == 404) return null;
            throw new IOException("HTTP " + code);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static boolean isAllowedDownloadUrl(URL u) {
        if (u == null || !"https".equalsIgnoreCase(u.getProtocol())) return false;
        String h = u.getHost();
        if (h == null) return false;
        String low = h.toLowerCase(Locale.US);
        return low.equals("github.com")
                || low.equals("api.github.com")
                || low.equals("objects.githubusercontent.com")
                || low.endsWith(".githubusercontent.com");
    }

    static HttpURLConnection openConnectionWithRedirects(String urlStr, String userAgent,
                                                         int connectTimeoutMs, int readTimeoutMs) throws Exception {
        if (urlStr == null || !urlStr.startsWith(ALLOWED_REPO_PREFIX)) {
            throw new IOException("Blocked untrusted download URL");
        }
        String current = urlStr;
        for (int i = 0; i < 6; i++) {
            URL target = new URL(current);
            if (!isAllowedDownloadUrl(target)) {
                throw new IOException("Blocked untrusted download URL");
            }
            HttpURLConnection conn = (HttpURLConnection) target.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("User-Agent", userAgent);
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("Invalid redirect");
                }
                current = new URL(target, loc).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    static long getContentLengthCompat(HttpURLConnection conn) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            return conn.getContentLengthLong();
        }
        return conn.getContentLength();
    }

    static String stripV(String v) {
        if (v == null) return "";
        String t = v.trim();
        if (t.startsWith("v") || t.startsWith("V")) {
            return t.substring(1);
        }
        return t;
    }

    static int compareVersions(String rawA, String rawB) {
        String a = stripV(rawA);
        String b = stripV(rawB);
        int dashA = a.indexOf('-');
        int dashB = b.indexOf('-');
        String coreA = dashA >= 0 ? a.substring(0, dashA) : a;
        String coreB = dashB >= 0 ? b.substring(0, dashB) : b;
        String preA = dashA >= 0 ? a.substring(dashA + 1) : "";
        String preB = dashB >= 0 ? b.substring(dashB + 1) : "";

        String[] pa = coreA.split("\\.");
        String[] pb = coreB.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? safeInt(pa[i]) : 0;
            int vb = i < pb.length ? safeInt(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        // Release (empty pre-release) is newer than pre-release of same numeric core.
        boolean hasPreA = !preA.isEmpty();
        boolean hasPreB = !preB.isEmpty();
        if (hasPreA != hasPreB) return hasPreA ? -1 : 1;
        return preA.compareToIgnoreCase(preB);
    }

    private static int safeInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static InstallerResult launchManualInstaller(Activity activity, File apkFile) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            try {
                Intent permIntent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(permIntent);
            } catch (Exception ignored) {
            }
            return InstallerResult.NEED_PERMISSION;
        }
        try {
            Uri uri = ApkFileProvider.getUriForFile(apkFile);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
            return InstallerResult.OPENED;
        } catch (Exception e) {
            return InstallerResult.FAILED;
        }
    }

    static void closeQuietly(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
