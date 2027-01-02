package com.cikuya.toolbox;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

public class XapkInstaller {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int BUF_SIZE = 64 * 1024;

    public interface OnCompleteListener {
        void onComplete(boolean success);
    }

    private static final class PackageInfoSummary {
        String displayName;
        String fileName;
        String appName;
        String packageName;
        String versionName;
        long totalBytes;
        boolean isSingleApk;
        int apkCount;
        int obbCount;
        boolean hasRoot;
        boolean abiCompatible = true;
        String selectedSplitAbi;
        int skippedSplitCount;
        String packageAbis;
        String deviceAbis;
        String error;
    }

    public static void showDialogForUri(final Activity activity, final Uri uri, final OnCompleteListener listener) {
        if (activity == null || uri == null) return;

        final View view = LayoutInflater.from(activity).inflate(R.layout.dialog_xapk, null);
        final TextView tvTitle = view.findViewById(R.id.tv_xapk_title);
        final TextView tvFile = view.findViewById(R.id.tv_xapk_filename);
        final View layoutInfo = view.findViewById(R.id.layout_xapk_info);
        final TextView tvDetails = view.findViewById(R.id.tv_xapk_details);
        final TextView tvMode = view.findViewById(R.id.tv_xapk_mode);
        final View layoutProgress = view.findViewById(R.id.layout_xapk_progress);
        final ProgressBar pb = view.findViewById(R.id.pb_xapk);
        final TextView tvStatus = view.findViewById(R.id.tv_xapk_status);
        final Button btnCancel = view.findViewById(R.id.btn_xapk_cancel);
        final Button btnInstall = view.findViewById(R.id.btn_xapk_install);

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(view)
                .setCancelable(false)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        final boolean[] cancelled = {false};
        final boolean[] installing = {false};
        final PackageInfoSummary[] summaryHolder = {null};

        btnCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cancelled[0] = true;
                dialog.dismiss();
            }
        });

        dialog.show();
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int margin = (int) (32 * dm.density);
        int maxW = (int) (380 * dm.density);
        int targetW = Math.min(Math.max(0, dm.widthPixels - margin), maxW);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(targetW, WindowManager.LayoutParams.WRAP_CONTENT);
        }

        // 1. Inspect selected file in background
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                final PackageInfoSummary info = inspect(activity, uri);
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (cancelled[0] || activity.isFinishing()) return;
                        summaryHolder[0] = info;
                        tvFile.setText(info.fileName != null ? info.fileName : uri.getLastPathSegment());
                        if (info.error != null) {
                            layoutProgress.setVisibility(View.GONE);
                            layoutInfo.setVisibility(View.VISIBLE);
                            tvDetails.setText(info.error);
                            tvMode.setText("Unsupported or corrupted file");
                            tvMode.setTextColor(Color.parseColor("#EF4444"));
                            btnCancel.setText("Close");
                            btnInstall.setVisibility(View.GONE);
                            return;
                        }

                        layoutProgress.setVisibility(View.GONE);
                        layoutInfo.setVisibility(View.VISIBLE);
                        tvTitle.setText(info.displayName != null ? info.displayName : "Install Package");

                        StringBuilder details = new StringBuilder();
                        if (info.packageName != null && !info.packageName.isEmpty()) {
                            details.append("Package: ").append(info.packageName);
                            if (info.versionName != null && !info.versionName.isEmpty()) {
                                details.append(" (v").append(info.versionName).append(")");
                            }
                            details.append("\n");
                        }
                        details.append("Size: ").append(formatBytes(info.totalBytes)).append("\n");
                        int installableCount = Math.max(1, info.apkCount - info.skippedSplitCount);
                        details.append("APKs: ").append(info.apkCount)
                                .append(info.isSingleApk ? " (standalone)" : " (split bundle)");
                        if (info.packageAbis != null && !info.packageAbis.isEmpty()) {
                            details.append("\nABI: ").append(info.packageAbis);
                            if (info.selectedSplitAbi != null) {
                                details.append(" (using ").append(info.selectedSplitAbi);
                                if (info.skippedSplitCount > 0) {
                                    details.append(", skipping ").append(info.skippedSplitCount);
                                }
                                details.append(")");
                            }
                        } else if (!info.isSingleApk) {
                            details.append("\nABI: universal / no native libs");
                        }
                        if (info.obbCount > 0) {
                            details.append("\nOBB files: ").append(info.obbCount);
                            if (!info.hasRoot) {
                                details.append(" (requires root on Android 11+)");
                            }
                        }
                        tvDetails.setText(details.toString());

                        if (!info.abiCompatible) {
                            tvMode.setText("Incompatible ABI — device supports " + info.deviceAbis);
                            tvMode.setTextColor(Color.parseColor("#EF4444"));
                            btnCancel.setText("Close");
                            btnInstall.setText("Incompatible");
                            btnInstall.setEnabled(false);
                            btnInstall.setAlpha(0.55f);
                            return;
                        }

                        if (info.hasRoot) {
                            tvMode.setText("Mode: Root (silent install " + installableCount + " APK"
                                    + (installableCount == 1 ? "" : "s")
                                    + (info.obbCount > 0 ? " + OBB" : "") + ")");
                            tvMode.setTextColor(Color.parseColor("#30D158"));
                        } else {
                            tvMode.setText("Mode: Standard Android installer");
                            tvMode.setTextColor(Color.parseColor("#60A5FA"));
                        }

                        btnInstall.setEnabled(true);
                        btnInstall.setAlpha(1f);
                    }
                });
            }
        });

        // 2. Execute install on tap
        btnInstall.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final PackageInfoSummary info = summaryHolder[0];
                if (info == null || installing[0]) return;
                installing[0] = true;
                btnInstall.setEnabled(false);
                btnInstall.setAlpha(0.55f);
                btnCancel.setEnabled(false);
                btnCancel.setAlpha(0.55f);
                layoutProgress.setVisibility(View.VISIBLE);
                pb.setIndeterminate(true);
                tvStatus.setText("Preparing...");

                EXECUTOR.execute(new Runnable() {
                    @Override
                    public void run() {
                        final String resultMsg;
                        final boolean success;
                        if (info.hasRoot) {
                            String err = installWithRoot(activity, uri, info, pb, tvStatus);
                            success = (err == null);
                            resultMsg = success
                                    ? ("Installed " + (info.displayName != null ? info.displayName : "package"))
                                    : ("Install failed: " + formatInstallError(err));
                        } else {
                            String err = installWithSession(activity, uri, info, pb, tvStatus);
                            success = (err == null);
                            resultMsg = success
                                    ? "Opening system installer..."
                                    : ("Install failed: " + formatInstallError(err));
                        }

                        MAIN.post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    dialog.dismiss();
                                } catch (Exception ignored) {
                                }
                                Toast.makeText(activity, resultMsg, success ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
                                if (listener != null) {
                                    listener.onComplete(success);
                                }
                            }
                        });
                    }
                });
            }
        });
    }

    private static PackageInfoSummary inspect(Activity activity, Uri uri) {
        PackageInfoSummary info = new PackageInfoSummary();
        info.hasRoot = RootInstaller.checkRootIfAllowed(activity);

        String name = "package";
        long size = 0;
        Cursor cursor = null;
        try {
            cursor = activity.getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                    null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int ni = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int si = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (ni >= 0 && !cursor.isNull(ni)) name = cursor.getString(ni);
                if (si >= 0 && !cursor.isNull(si)) size = cursor.getLong(si);
            }
        } catch (Throwable ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        info.fileName = name;
        info.totalBytes = size;

        String lower = name != null ? name.toLowerCase(Locale.US) : "";
        boolean looksLikeApk = lower.endsWith(".apk");

        String[] deviceAbis = getDeviceAbis();
        info.deviceAbis = joinStrings(deviceAbis);
        Set<String> deviceAbiSet = new HashSet<>(Arrays.asList(deviceAbis));
        Set<String> splitAbis = new LinkedHashSet<>();
        Set<String> embeddedAbis = new LinkedHashSet<>();
        int splitAbiApkCount = 0;
        String largestApkEntry = null;
        long largestApkSize = -1L;

        // Prefer ZipFile (reads Central Directory; handles APKPure STORED + data-descriptor XAPKs)
        OpenedZip opened = openZipFile(activity, uri);
        if (opened != null) {
            try {
                boolean hasManifestXml = false;
                boolean hasClassesDex = false;
                Enumeration<? extends ZipEntry> entries = opened.zipFile.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (entry.isDirectory()) continue;
                    String en = entry.getName();
                    if (en == null || en.startsWith("__MACOSX/")) continue;
                    String enLow = en.toLowerCase(Locale.US);
                    if ("androidmanifest.xml".equals(enLow)) {
                        hasManifestXml = true;
                    } else if (enLow.endsWith(".dex") && !enLow.contains("/")) {
                        hasClassesDex = true;
                    } else if (enLow.startsWith("lib/") && enLow.endsWith(".so") && !isPlaceholderLib(enLow, entry.getSize())) {
                        String libAbi = extractLibAbi(enLow);
                        if (libAbi != null) embeddedAbis.add(libAbi);
                    } else if (enLow.endsWith(".apk")) {
                        info.apkCount++;
                        String splitAbi = detectSplitAbi(enLow);
                        if (splitAbi != null) {
                            splitAbis.add(splitAbi);
                            splitAbiApkCount++;
                        }
                        long es = entry.getSize();
                        String baseName = enLow;
                        int sl = baseName.lastIndexOf('/');
                        if (sl >= 0) baseName = baseName.substring(sl + 1);
                        boolean isLikelyBase = "base.apk".equals(baseName)
                                || (info.packageName != null && baseName.equals(info.packageName.toLowerCase(Locale.US) + ".apk"));
                        if (isLikelyBase) {
                            largestApkEntry = en;
                            largestApkSize = Long.MAX_VALUE;
                        } else if (largestApkEntry == null || es > largestApkSize) {
                            largestApkEntry = en;
                            largestApkSize = es;
                        }
                    } else if (enLow.contains("android/obb/") && enLow.endsWith(".obb")) {
                        info.obbCount++;
                    } else if ("manifest.json".equals(enLow) || "info.json".equals(enLow)) {
                        InputStream jis = null;
                        try {
                            jis = opened.zipFile.getInputStream(entry);
                            parseMetadataJson(jis, enLow, info);
                        } catch (Throwable ignored) {
                        } finally {
                            closeQuietly(jis);
                        }
                    }
                }

                if (info.apkCount == 0 && (looksLikeApk || (hasManifestXml && hasClassesDex))) {
                    info.isSingleApk = true;
                    info.apkCount = 1;
                }
                if (info.apkCount == 0) {
                    info.error = "No APK files found inside this archive.";
                    return info;
                }

                if (!info.isSingleApk && splitAbis.isEmpty() && embeddedAbis.isEmpty() && largestApkEntry != null) {
                    ZipEntry targetEntry = opened.zipFile.getEntry(largestApkEntry);
                    if (targetEntry != null) {
                        scanZipEntryAbis(opened.zipFile, targetEntry, embeddedAbis);
                    }
                }

                applyAbiSummary(info, deviceAbis, deviceAbiSet, splitAbis, splitAbiApkCount, embeddedAbis);
                applyDisplayName(info, name);
                return info;
            } catch (Throwable t) {
                info.error = "Failed to read file: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                return info;
            } finally {
                closeQuietly(opened);
            }
        }

        // Fallback: streaming ZipInputStream if FileDescriptor is unavailable
        InputStream in = null;
        ZipInputStream zis = null;
        try {
            in = activity.getContentResolver().openInputStream(uri);
            if (in == null) {
                info.error = "Unable to open selected file.";
                return info;
            }
            zis = new ZipInputStream(new BufferedInputStream(in, BUF_SIZE));
            ZipEntry entry;
            boolean hasManifestXml = false;
            boolean hasClassesDex = false;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                String en = entry.getName();
                if (en == null || en.startsWith("__MACOSX/")) {
                    zis.closeEntry();
                    continue;
                }
                String enLow = en.toLowerCase(Locale.US);
                if ("androidmanifest.xml".equals(enLow)) {
                    hasManifestXml = true;
                } else if (enLow.endsWith(".dex") && !enLow.contains("/")) {
                    hasClassesDex = true;
                } else if (enLow.startsWith("lib/") && enLow.endsWith(".so") && !isPlaceholderLib(enLow, entry.getSize())) {
                    String libAbi = extractLibAbi(enLow);
                    if (libAbi != null) embeddedAbis.add(libAbi);
                } else if (enLow.endsWith(".apk")) {
                    info.apkCount++;
                    String splitAbi = detectSplitAbi(enLow);
                    if (splitAbi != null) {
                        splitAbis.add(splitAbi);
                        splitAbiApkCount++;
                    }
                    long es = entry.getSize();
                    String baseName = enLow;
                    int sl = baseName.lastIndexOf('/');
                    if (sl >= 0) baseName = baseName.substring(sl + 1);
                    boolean isLikelyBase = "base.apk".equals(baseName)
                            || (info.packageName != null && baseName.equals(info.packageName.toLowerCase(Locale.US) + ".apk"));
                    if (isLikelyBase) {
                        largestApkEntry = en;
                        largestApkSize = Long.MAX_VALUE;
                    } else if (largestApkEntry == null || es > largestApkSize) {
                        largestApkEntry = en;
                        largestApkSize = es;
                    }
                } else if (enLow.contains("android/obb/") && enLow.endsWith(".obb")) {
                    info.obbCount++;
                } else if ("manifest.json".equals(enLow)) {
                    try {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[4096];
                        int n;
                        while ((n = zis.read(buf)) > 0 && bos.size() < 256 * 1024) {
                            bos.write(buf, 0, n);
                        }
                        JSONObject json = new JSONObject(bos.toString("UTF-8"));
                        if (info.appName == null) info.appName = json.optString("name", null);
                        if (info.packageName == null) info.packageName = json.optString("package_name", null);
                        if (info.versionName == null) info.versionName = json.optString("version_name", null);
                    } catch (Throwable ignored) {
                    }
                } else if ("info.json".equals(enLow)) {
                    try {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[4096];
                        int n;
                        while ((n = zis.read(buf)) > 0 && bos.size() < 256 * 1024) {
                            bos.write(buf, 0, n);
                        }
                        JSONObject json = new JSONObject(bos.toString("UTF-8"));
                        if (info.appName == null) info.appName = json.optString("app_name", null);
                        if (info.packageName == null) info.packageName = json.optString("pname", null);
                        if (info.versionName == null) info.versionName = json.optString("release_version", null);
                    } catch (Throwable ignored) {
                    }
                }
                zis.closeEntry();
            }

            if (info.apkCount == 0 && (looksLikeApk || (hasManifestXml && hasClassesDex))) {
                info.isSingleApk = true;
                info.apkCount = 1;
            }
            if (info.apkCount == 0) {
                info.error = "No APK files found inside this archive.";
                return info;
            }

            // Pass 2: if split bundle has no ABI-named splits, scan the largest APK entry in a fresh stream
            if (!info.isSingleApk && splitAbis.isEmpty() && embeddedAbis.isEmpty() && largestApkEntry != null) {
                scanTargetApkAbis(activity, uri, largestApkEntry, embeddedAbis);
            }

            applyAbiSummary(info, deviceAbis, deviceAbiSet, splitAbis, splitAbiApkCount, embeddedAbis);
            applyDisplayName(info, name);
        } catch (Throwable t) {
            info.error = "Failed to read file: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
        } finally {
            closeQuietly(zis);
            closeQuietly(in);
        }
        return info;
    }

    private static String installWithRoot(Activity activity, Uri uri, PackageInfoSummary info,
                                          final ProgressBar pb, final TextView tvStatus) {
        File tempDir = new File(activity.getCacheDir(), "xapk_tmp_" + System.currentTimeMillis());
        List<File> apkFiles = new ArrayList<>();
        List<String> obbRelPaths = new ArrayList<>();
        try {
            if (!tempDir.mkdirs() && !tempDir.isDirectory()) {
                return "Unable to create temp directory";
            }

            final long maxTotalBytes = 4L * 1024L * 1024L * 1024L;
            final int maxEntries = 10_000;
            int entryCount = 0;

            updateProgress(pb, tvStatus, 0, false, "Extracting package...");
            long written = 0;
            long total = Math.max(1L, info.totalBytes);
            byte[] buf = new byte[BUF_SIZE];

            if (info.isSingleApk) {
                File outFile = new File(tempDir, "base.apk");
                InputStream in = null;
                FileOutputStream out = null;
                try {
                    in = activity.getContentResolver().openInputStream(uri);
                    if (in == null) return "Cannot read file";
                    out = new FileOutputStream(outFile);
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        written += n;
                        if (written > maxTotalBytes) throw new SecurityException("Archive exceeds size limit");
                        out.write(buf, 0, n);
                        int pct = (int) Math.min(99, (written * 100L) / total);
                        updateProgress(pb, tvStatus, pct, info.totalBytes <= 0, "Extracting... " + pct + "%");
                    }
                    out.flush();
                } finally {
                    closeQuietly(out);
                    closeQuietly(in);
                }
                apkFiles.add(outFile);
            } else {
                OpenedZip opened = openZipFile(activity, uri);
                if (opened != null) {
                    try {
                        Enumeration<? extends ZipEntry> entries = opened.zipFile.entries();
                        int idx = 0;
                        while (entries.hasMoreElements()) {
                            if (++entryCount > maxEntries) throw new SecurityException("Archive has too many entries");
                            ZipEntry entry = entries.nextElement();
                            if (entry.isDirectory()) continue;
                            String en = entry.getName();
                            if (en == null || en.startsWith("__MACOSX/") || !isSafeArchiveEntry(en)) continue;
                            String enLow = en.toLowerCase(Locale.US);
                            if (enLow.endsWith(".apk")) {
                                if (shouldSkipSplit(enLow, info)) continue;
                                idx++;
                                File outFile = safeChild(tempDir, "split_" + idx + "_" + sanitizeName(en));
                                InputStream eis = null;
                                FileOutputStream out = null;
                                try {
                                    eis = opened.zipFile.getInputStream(entry);
                                    out = new FileOutputStream(outFile);
                                    int n;
                                    while ((n = eis.read(buf)) > 0) {
                                        written += n;
                                        if (written > maxTotalBytes) throw new SecurityException("Archive exceeds size limit");
                                        out.write(buf, 0, n);
                                        int pct = (int) Math.min(99, (written * 100L) / total);
                                        updateProgress(pb, tvStatus, pct, info.totalBytes <= 0,
                                                "Extracting APKs... " + (info.totalBytes > 0 ? pct + "%" : formatBytes(written)));
                                    }
                                    out.flush();
                                } finally {
                                    closeQuietly(out);
                                    closeQuietly(eis);
                                }
                                apkFiles.add(outFile);
                            } else if (enLow.contains("android/obb/") && enLow.endsWith(".obb")) {
                                int obbPos = enLow.indexOf("android/obb/");
                                String rel = en.substring(obbPos + "android/obb/".length());
                                if (isSafeArchiveEntry(rel)) {
                                    File obbOut = safeChild(new File(tempDir, "obb"), rel);
                                    File parent = obbOut.getParentFile();
                                    if (parent != null) parent.mkdirs();
                                    InputStream eis = null;
                                    FileOutputStream out = null;
                                    try {
                                        eis = opened.zipFile.getInputStream(entry);
                                        out = new FileOutputStream(obbOut);
                                        int n;
                                        while ((n = eis.read(buf)) > 0) {
                                            written += n;
                                            if (written > maxTotalBytes) throw new SecurityException("Archive exceeds size limit");
                                            out.write(buf, 0, n);
                                            int pct = (int) Math.min(99, (written * 100L) / total);
                                            updateProgress(pb, tvStatus, pct, info.totalBytes <= 0,
                                                    "Extracting OBB... " + (info.totalBytes > 0 ? pct + "%" : formatBytes(written)));
                                        }
                                        out.flush();
                                    } finally {
                                        closeQuietly(out);
                                        closeQuietly(eis);
                                    }
                                    obbRelPaths.add(rel);
                                }
                            }
                        }
                    } finally {
                        closeQuietly(opened);
                    }
                } else {
                    InputStream in = null;
                    ZipInputStream zis = null;
                    try {
                        in = activity.getContentResolver().openInputStream(uri);
                        if (in == null) return "Cannot read archive";
                        zis = new ZipInputStream(new BufferedInputStream(in, BUF_SIZE));
                        ZipEntry entry;
                        int idx = 0;
                        while ((entry = zis.getNextEntry()) != null) {
                            if (++entryCount > maxEntries) throw new SecurityException("Archive has too many entries");
                            if (entry.isDirectory()) {
                                zis.closeEntry();
                                continue;
                            }
                            String en = entry.getName();
                            if (en == null || en.startsWith("__MACOSX/") || !isSafeArchiveEntry(en)) {
                                zis.closeEntry();
                                continue;
                            }
                            String enLow = en.toLowerCase(Locale.US);
                            if (enLow.endsWith(".apk")) {
                                if (shouldSkipSplit(enLow, info)) {
                                    zis.closeEntry();
                                    continue;
                                }
                                idx++;
                                File outFile = safeChild(tempDir, "split_" + idx + "_" + sanitizeName(en));
                                FileOutputStream out = null;
                                try {
                                    out = new FileOutputStream(outFile);
                                    int n;
                                    while ((n = zis.read(buf)) > 0) {
                                        written += n;
                                        if (written > maxTotalBytes) throw new SecurityException("Archive exceeds size limit");
                                        out.write(buf, 0, n);
                                        int pct = (int) Math.min(99, (written * 100L) / total);
                                        updateProgress(pb, tvStatus, pct, info.totalBytes <= 0,
                                                "Extracting APKs... " + (info.totalBytes > 0 ? pct + "%" : formatBytes(written)));
                                    }
                                    out.flush();
                                } finally {
                                    closeQuietly(out);
                                }
                                apkFiles.add(outFile);
                            } else if (enLow.contains("android/obb/") && enLow.endsWith(".obb")) {
                                int obbPos = enLow.indexOf("android/obb/");
                                String rel = en.substring(obbPos + "android/obb/".length());
                                if (isSafeArchiveEntry(rel)) {
                                    File obbOut = safeChild(new File(tempDir, "obb"), rel);
                                    File parent = obbOut.getParentFile();
                                    if (parent != null) parent.mkdirs();
                                    FileOutputStream out = null;
                                    try {
                                        out = new FileOutputStream(obbOut);
                                        int n;
                                        while ((n = zis.read(buf)) > 0) {
                                            written += n;
                                            if (written > maxTotalBytes) throw new SecurityException("Archive exceeds size limit");
                                            out.write(buf, 0, n);
                                            int pct = (int) Math.min(99, (written * 100L) / total);
                                            updateProgress(pb, tvStatus, pct, info.totalBytes <= 0,
                                                    "Extracting OBB... " + (info.totalBytes > 0 ? pct + "%" : formatBytes(written)));
                                        }
                                        out.flush();
                                    } finally {
                                        closeQuietly(out);
                                    }
                                    obbRelPaths.add(rel);
                                }
                            }
                            zis.closeEntry();
                        }
                    } finally {
                        closeQuietly(zis);
                        closeQuietly(in);
                    }
                }
            }

            if (apkFiles.isEmpty()) {
                return "No APK extracted";
            }

            // Install using pm install-create / install-write / install-commit (piping via stdin for full SELinux compatibility)
            updateProgress(pb, tvStatus, 0, true, "Installing " + apkFiles.size() + " APK(s)...");
            RootInstaller.InstallResult createRes = RootInstaller.runShell("pm install-create -r");
            if (!createRes.success || createRes.message == null) {
                return "pm install-create failed: " + createRes.message;
            }
            String sid = parseSessionId(createRes.message);
            if (sid == null) {
                // Fallback for single APK on older Android builds
                if (apkFiles.size() == 1) {
                    String path = shellQuote(apkFiles.get(0).getAbsolutePath());
                    RootInstaller.InstallResult r = RootInstaller.runShell("cat " + path + " | pm install -r -S " + apkFiles.get(0).length());
                    if (!r.success) return r.message;
                } else {
                    return "Invalid install session response";
                }
            } else {
                for (int i = 0; i < apkFiles.size(); i++) {
                    File f = apkFiles.get(i);
                    updateProgress(pb, tvStatus, 0, true, "Writing APK " + (i + 1) + "/" + apkFiles.size() + "...");
                    // Stage inside a root-owned 0700 mktemp dir (SELinux-readable, avoids predictable world-writable paths).
                    String cmd = "umask 077 && D=$(mktemp -d /data/local/tmp/cikuya_xapk.XXXXXX) && "
                            + "[ ! -L \"$D\" ] && chmod 700 \"$D\" && "
                            + "T=\"$D/split.apk\" && cp " + shellQuote(f.getAbsolutePath()) + " \"$T\" "
                            + "&& chmod 600 \"$T\" "
                            + "&& pm install-write -S " + f.length()
                            + " " + sid + " " + shellQuote(f.getName()) + " \"$T\"; "
                            + "RC=$?; rm -rf \"$D\"; exit $RC";
                    RootInstaller.InstallResult wr = RootInstaller.runShellWithTimeout(cmd, 180L);
                    if (!wr.success) {
                        RootInstaller.runShell("pm install-abandon " + sid);
                        return "Write failed: " + wr.message;
                    }
                }
                updateProgress(pb, tvStatus, 0, true, "Finalizing install...");
                RootInstaller.InstallResult commitRes = RootInstaller.runShell("pm install-commit " + sid);
                if (!commitRes.success) {
                    RootInstaller.runShell("pm install-abandon " + sid);
                    return "Commit failed: " + commitRes.message;
                }
            }

            // Copy OBB files if present (strictly scoped to the archive's own valid package name)
            if (!obbRelPaths.isEmpty()) {
                if (info.packageName == null || !RootInstaller.isValidPackageName(info.packageName)) {
                    return "OBB skipped: missing or invalid package name";
                }
                String expectedPrefix = info.packageName + "/";
                File obbBase = new File("/sdcard/Android/obb");
                File pkgObbDir = new File(obbBase, info.packageName);
                for (int i = 0; i < obbRelPaths.size(); i++) {
                    String rel = obbRelPaths.get(i);
                    if (!rel.startsWith(expectedPrefix)) {
                        return "Blocked OBB entry outside " + info.packageName;
                    }
                    updateProgress(pb, tvStatus, 0, true, "Copying OBB " + (i + 1) + "/" + obbRelPaths.size() + "...");
                    File src = safeChild(new File(tempDir, "obb"), rel);
                    File dst = safeChild(obbBase, rel);
                    File dstParent = dst.getParentFile();
                    if (dstParent != null) {
                        String qBase = shellQuote(obbBase.getAbsolutePath());
                        String qPkgDir = shellQuote(pkgObbDir.getAbsolutePath());
                        String qParent = shellQuote(dstParent.getAbsolutePath());
                        String qDst = shellQuote(dst.getAbsolutePath());
                        String cmd = "[ ! -L " + qBase + " ]"
                                + " && mkdir -p " + qPkgDir
                                + " && [ ! -L " + qPkgDir + " ]"
                                + " && mkdir -p " + qParent
                                + " && [ ! -L " + qParent + " ]"
                                + " && [ ! -L " + qDst + " ]"
                                + " && cp -f " + shellQuote(src.getAbsolutePath()) + " " + qDst
                                + " && chmod 644 " + qDst;
                        RootInstaller.runShell(cmd);
                    }
                }
            }
            return null;
        } catch (Throwable t) {
            return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        } finally {
            deleteRecursive(tempDir);
        }
    }

    private static boolean isSafeArchiveEntry(String rel) {
        if (rel == null || rel.isEmpty() || rel.startsWith("/") || rel.contains("\\") || rel.indexOf('\0') >= 0) {
            return false;
        }
        String[] parts = rel.split("/");
        for (String p : parts) {
            if (p.equals("..")) return false;
        }
        return true;
    }

    private static File safeChild(File baseDir, String rel) throws Exception {
        if (!isSafeArchiveEntry(rel)) {
            throw new SecurityException("Invalid archive entry path");
        }
        String baseCanon = baseDir.getCanonicalPath() + File.separator;
        File target = new File(baseDir, rel);
        if (!target.getCanonicalPath().startsWith(baseCanon)) {
            throw new SecurityException("Zip path traversal blocked");
        }
        return target;
    }

    private static String installWithSession(Activity activity, Uri uri, PackageInfoSummary info,
                                             final ProgressBar pb, final TextView tvStatus) {
        PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
        PackageInstaller.Session session = null;
        int sessionId = -1;
        try {
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            if (info.packageName != null && !info.packageName.isEmpty()) {
                params.setAppPackageName(info.packageName);
            }
            sessionId = installer.createSession(params);
            session = installer.openSession(sessionId);

            long written = 0;
            long total = Math.max(1L, info.totalBytes);
            byte[] buf = new byte[BUF_SIZE];

            if (info.isSingleApk) {
                InputStream in = null;
                OutputStream out = null;
                try {
                    in = activity.getContentResolver().openInputStream(uri);
                    if (in == null) return "Cannot read file";
                    out = session.openWrite("base.apk", 0, info.totalBytes > 0 ? info.totalBytes : -1);
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        written += n;
                        int pct = (int) Math.min(99, (written * 100L) / total);
                        updateProgress(pb, tvStatus, pct, info.totalBytes <= 0, "Preparing... " + pct + "%");
                    }
                    session.fsync(out);
                } finally {
                    closeQuietly(out);
                    closeQuietly(in);
                }
            } else {
                int count = 0;
                int expectedTotal = Math.max(1, info.apkCount - info.skippedSplitCount);
                OpenedZip opened = openZipFile(activity, uri);
                if (opened != null) {
                    try {
                        Enumeration<? extends ZipEntry> entries = opened.zipFile.entries();
                        while (entries.hasMoreElements()) {
                            ZipEntry entry = entries.nextElement();
                            if (entry.isDirectory()) continue;
                            String en = entry.getName();
                            if (en == null || en.startsWith("__MACOSX/") || !isSafeArchiveEntry(en)) continue;
                            String enLow = en.toLowerCase(Locale.US);
                            if (enLow.endsWith(".apk")) {
                                if (shouldSkipSplit(enLow, info)) continue;
                                count++;
                                String splitName = "split_" + count + "_" + sanitizeName(en);
                                long entrySize = entry.getSize();
                                InputStream eis = null;
                                OutputStream out = null;
                                try {
                                    eis = opened.zipFile.getInputStream(entry);
                                    out = session.openWrite(splitName, 0, entrySize > 0 ? entrySize : -1);
                                    int n;
                                    while ((n = eis.read(buf)) > 0) {
                                        out.write(buf, 0, n);
                                        written += n;
                                        int pct = (int) Math.min(99, (written * 100L) / total);
                                        updateProgress(pb, tvStatus, pct, info.totalBytes <= 0,
                                                "Streaming APK " + count + "/" + expectedTotal + "... "
                                                        + (info.totalBytes > 0 ? pct + "%" : formatBytes(written)));
                                    }
                                    session.fsync(out);
                                } finally {
                                    closeQuietly(out);
                                    closeQuietly(eis);
                                }
                            }
                        }
                    } finally {
                        closeQuietly(opened);
                    }
                } else {
                    InputStream in = null;
                    ZipInputStream zis = null;
                    try {
                        in = activity.getContentResolver().openInputStream(uri);
                        if (in == null) return "Cannot read archive";
                        zis = new ZipInputStream(new BufferedInputStream(in, BUF_SIZE));
                        ZipEntry entry;
                        while ((entry = zis.getNextEntry()) != null) {
                            if (entry.isDirectory()) {
                                zis.closeEntry();
                                continue;
                            }
                            String en = entry.getName();
                            if (en == null || en.startsWith("__MACOSX/") || !isSafeArchiveEntry(en)) {
                                zis.closeEntry();
                                continue;
                            }
                            if (en.toLowerCase(Locale.US).endsWith(".apk")) {
                                if (shouldSkipSplit(en.toLowerCase(Locale.US), info)) {
                                    zis.closeEntry();
                                    continue;
                                }
                                count++;
                                String splitName = "split_" + count + "_" + sanitizeName(en);
                                long entrySize = entry.getSize();
                                OutputStream out = null;
                                try {
                                    out = session.openWrite(splitName, 0, entrySize > 0 ? entrySize : -1);
                                    int n;
                                    while ((n = zis.read(buf)) > 0) {
                                        out.write(buf, 0, n);
                                        written += n;
                                        int pct = (int) Math.min(99, (written * 100L) / total);
                                        updateProgress(pb, tvStatus, pct, info.totalBytes <= 0,
                                                "Streaming APK " + count + "/" + expectedTotal + "... "
                                                        + (info.totalBytes > 0 ? pct + "%" : formatBytes(written)));
                                    }
                                    session.fsync(out);
                                } finally {
                                    closeQuietly(out);
                                }
                            }
                            zis.closeEntry();
                        }
                    } finally {
                        closeQuietly(zis);
                        closeQuietly(in);
                    }
                }
                if (count == 0) {
                    session.abandon();
                    return "No APK entries found";
                }
            }

            Intent cbIntent = new Intent(activity, PackageInstallReceiver.class);
            cbIntent.setAction(PackageInstallReceiver.ACTION_INSTALL_RESULT);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) {
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pi = PendingIntent.getBroadcast(activity, sessionId, cbIntent, flags);
            session.commit(pi.getIntentSender());
            session.close();
            session = null;
            return null;
        } catch (Throwable t) {
            if (session != null) {
                try {
                    session.abandon();
                } catch (Throwable ignored) {
                }
            } else if (sessionId >= 0) {
                try {
                    installer.abandonSession(sessionId);
                } catch (Throwable ignored) {
                }
            }
            return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        }
    }

    private static void updateProgress(final ProgressBar pb, final TextView tvStatus,
                                       final int progress, final boolean indeterminate, final String text) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                pb.setIndeterminate(indeterminate);
                if (!indeterminate) {
                    pb.setProgress(progress);
                }
                tvStatus.setText(text);
            }
        });
    }

    private static String parseSessionId(String out) {
        // Output format: "Success: created install session [123456789]"
        int start = out.indexOf('[');
        int end = out.indexOf(']');
        if (start >= 0 && end > start + 1) {
            String num = out.substring(start + 1, end).trim();
            if (num.matches("\\d+")) return num;
        }
        return null;
    }

    private static String sanitizeName(String path) {
        String name = path;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String shellQuote(String s) {
        return RootInstaller.shellQuote(s);
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        f.delete();
    }

    private static void closeQuietly(java.io.Closeable c) {
        HttpHelper.closeQuietly(c);
    }

    static String formatInstallError(String raw) {
        if (raw == null || raw.isEmpty()) return "Install failed";
        if (raw.contains("INSTALL_FAILED_NO_MATCHING_ABIS")) {
            return "Incompatible ABI — device supports " + joinStrings(getDeviceAbis());
        }
        return raw;
    }

    @SuppressWarnings("deprecation")
    static String[] getDeviceAbis() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
                && Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) {
            return Build.SUPPORTED_ABIS;
        }
        List<String> list = new ArrayList<>();
        if (Build.CPU_ABI != null && !Build.CPU_ABI.isEmpty()) list.add(Build.CPU_ABI);
        if (Build.CPU_ABI2 != null && !Build.CPU_ABI2.isEmpty() && !list.contains(Build.CPU_ABI2)) {
            list.add(Build.CPU_ABI2);
        }
        return list.toArray(new String[0]);
    }

    private static String pickBestAbi(String[] deviceAbis, Set<String> availableAbis) {
        for (String abi : deviceAbis) {
            if (availableAbis.contains(abi)) return abi;
        }
        return null;
    }

    private static boolean shouldSkipSplit(String entryNameLower, PackageInfoSummary info) {
        if (info.selectedSplitAbi == null) return false;
        String splitAbi = detectSplitAbi(entryNameLower);
        return splitAbi != null && !splitAbi.equals(info.selectedSplitAbi);
    }

    private static String detectSplitAbi(String entryNameLower) {
        String base = entryNameLower;
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        if (!base.contains("config.")) return null;
        if (base.contains("arm64_v8a") || base.contains("arm64-v8a")) return "arm64-v8a";
        if (base.contains("armeabi_v7a") || base.contains("armeabi-v7a")) return "armeabi-v7a";
        if (base.contains("armeabi")) return "armeabi";
        if (base.contains("x86_64")) return "x86_64";
        if (base.contains("x86")) return "x86";
        return null;
    }

    static boolean isPlaceholderLib(String entryNameLower, long size) {
        return size == 0 || entryNameLower.endsWith("/libplaceholder.so");
    }

    static String extractLibAbi(String entryNameLower) {
        // Format: lib/<abi>/something.so
        int slash = entryNameLower.indexOf('/', 4);
        if (slash <= 4) return null;
        String abi = entryNameLower.substring(4, slash);
        if ("arm64-v8a".equals(abi) || "armeabi-v7a".equals(abi) || "armeabi".equals(abi)
                || "x86_64".equals(abi) || "x86".equals(abi)) {
            return abi;
        }
        return null;
    }

    private static final class OpenedZip implements java.io.Closeable {
        final ZipFile zipFile;
        final ParcelFileDescriptor pfd;

        OpenedZip(ZipFile zipFile, ParcelFileDescriptor pfd) {
            this.zipFile = zipFile;
            this.pfd = pfd;
        }

        @Override
        public void close() {
            closeQuietly(zipFile);
            closeQuietly(pfd);
        }
    }

    private static OpenedZip openZipFile(Activity activity, Uri uri) {
        ParcelFileDescriptor pfd = null;
        try {
            pfd = activity.getContentResolver().openFileDescriptor(uri, "r");
            if (pfd == null) return null;
            ZipFile zf = new ZipFile(new File("/proc/self/fd/" + pfd.getFd()));
            return new OpenedZip(zf, pfd);
        } catch (Throwable ignored) {
            closeQuietly(pfd);
            return null;
        }
    }

    private static void parseMetadataJson(InputStream is, String enLow, PackageInfoSummary info) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0 && bos.size() < 256 * 1024) {
            bos.write(buf, 0, n);
        }
        JSONObject json = new JSONObject(bos.toString("UTF-8"));
        if ("manifest.json".equals(enLow)) {
            if (info.appName == null) info.appName = json.optString("name", null);
            if (info.packageName == null) info.packageName = json.optString("package_name", null);
            if (info.versionName == null) info.versionName = json.optString("version_name", null);
        } else if ("info.json".equals(enLow)) {
            if (info.appName == null) info.appName = json.optString("app_name", null);
            if (info.packageName == null) info.packageName = json.optString("pname", null);
            if (info.versionName == null) info.versionName = json.optString("release_version", null);
        }
    }

    private static void applyAbiSummary(PackageInfoSummary info, String[] deviceAbis,
                                        Set<String> deviceAbiSet, Set<String> splitAbis,
                                        int splitAbiApkCount, Set<String> embeddedAbis) {
        if (!splitAbis.isEmpty()) {
            info.packageAbis = joinStrings(splitAbis.toArray(new String[0]));
            String best = pickBestAbi(deviceAbis, splitAbis);
            if (best != null) {
                info.abiCompatible = true;
                info.selectedSplitAbi = best;
                info.skippedSplitCount = Math.max(0, splitAbiApkCount - 1);
            } else {
                info.abiCompatible = false;
            }
        } else if (!embeddedAbis.isEmpty()) {
            info.packageAbis = joinStrings(embeddedAbis.toArray(new String[0]));
            boolean matches = false;
            for (String a : embeddedAbis) {
                if (deviceAbiSet.contains(a)) {
                    matches = true;
                    break;
                }
            }
            info.abiCompatible = matches;
        } else {
            info.abiCompatible = true;
        }
    }

    private static void applyDisplayName(PackageInfoSummary info, String fileName) {
        if (info.appName != null && !info.appName.isEmpty()) {
            info.displayName = info.appName;
        } else {
            String clean = fileName != null ? fileName : "package";
            int dot = clean.lastIndexOf('.');
            if (dot > 0) clean = clean.substring(0, dot);
            info.displayName = clean;
        }
    }

    private static void scanZipEntryAbis(ZipFile zipFile, ZipEntry targetEntry, Set<String> outAbis) {
        InputStream eis = null;
        ZipInputStream inner = null;
        try {
            eis = zipFile.getInputStream(targetEntry);
            inner = new ZipInputStream(new BufferedInputStream(eis, BUF_SIZE));
            ZipEntry e;
            while ((e = inner.getNextEntry()) != null) {
                if (!e.isDirectory()) {
                    String n = e.getName();
                    if (n != null) {
                        String nl = n.toLowerCase(Locale.US);
                        if (nl.startsWith("lib/") && nl.endsWith(".so") && !isPlaceholderLib(nl, e.getSize())) {
                            String abi = extractLibAbi(nl);
                            if (abi != null) outAbis.add(abi);
                        }
                    }
                }
                inner.closeEntry();
            }
        } catch (Throwable ignored) {
        } finally {
            closeQuietly(inner);
            closeQuietly(eis);
        }
    }

    private static void scanTargetApkAbis(Activity activity, Uri uri, String targetEntry, Set<String> outAbis) {
        InputStream in = null;
        ZipInputStream outer = null;
        ZipInputStream inner = null;
        try {
            in = activity.getContentResolver().openInputStream(uri);
            if (in == null) return;
            outer = new ZipInputStream(new BufferedInputStream(in, BUF_SIZE));
            ZipEntry entry;
            while ((entry = outer.getNextEntry()) != null) {
                if (!entry.isDirectory() && targetEntry.equals(entry.getName())) {
                    inner = new ZipInputStream(new FilterInputStream(outer) {
                        @Override
                        public void close() {
                            // Do not close outer ZipInputStream before finally block.
                        }
                    });
                    ZipEntry e;
                    while ((e = inner.getNextEntry()) != null) {
                        if (!e.isDirectory()) {
                            String n = e.getName();
                            if (n != null) {
                                String nl = n.toLowerCase(Locale.US);
                                if (nl.startsWith("lib/") && nl.endsWith(".so") && !isPlaceholderLib(nl, e.getSize())) {
                                    String abi = extractLibAbi(nl);
                                    if (abi != null) outAbis.add(abi);
                                }
                            }
                        }
                        inner.closeEntry();
                    }
                    // Immediately stop iterating outer after inspecting target APK.
                    return;
                }
                outer.closeEntry();
            }
        } catch (Throwable ignored) {
        } finally {
            closeQuietly(inner);
            closeQuietly(outer);
            closeQuietly(in);
        }
    }

    static String joinStrings(String[] arr) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(arr[i]);
        }
        return sb.toString();
    }

    static String formatBytes(long bytes) {
        if (bytes <= 0) return "Unknown size";
        double gb = bytes / (1024.0 * 1024.0 * 1024.0);
        if (gb >= 1.0) return String.format(Locale.US, "%.2f GB", gb);
        double mb = bytes / (1024.0 * 1024.0);
        if (mb >= 1.0) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
    }
}
