package com.cikuya.toolbox;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Lightweight pure-Java APK Cloner using MT Manager's fast method:
 * patches only AndroidManifest.xml (AXML) and resources.arsc, zipaligns
 * STORED entries (4B for resources.arsc, 16KB for .so), and signs with a
 * unique per-device RSA-2048 APK Signature Scheme v2 keypair.
 */
final class ApkCloner {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int BUF_SIZE = 64 * 1024;
    private static final int PAGE_ALIGN_SO = 16384;
    private static final String BLACKLIST_PREFIX = "com.cikuya.";
    static final String GLOBAL_KEY_CLONE_FOLDERS = "cikuya_clone_folders";
    private static final int SOURCE_STORAGE = 0;
    private static final int SOURCE_INSTALLED = 1;
    private static int lastPickRequestCode = 4102;
    private static int lastSourceMode = SOURCE_INSTALLED;

    private static boolean isBlacklistedPackage(String pkg) {
        return pkg != null && pkg.toLowerCase(Locale.US).startsWith(BLACKLIST_PREFIX);
    }

    interface OnCompleteListener {
        void onComplete(boolean success);
    }

    private static final class CloneSummary {
        String sourceLabel;
        String fileName;
        String packageName;
        String versionName;
        long totalBytes;
        String protection; // null = none detected
        String packageAbis;
        String deviceAbis;
        boolean abiCompatible = true;
        boolean hasRoot;
        boolean isSplitApp;
        boolean isGame;
        String error;
    }

    private static final class CdEntry {
        final byte[] nameBytes;
        final int method;
        final int dosTime;
        final int dosDate;
        final long crc;
        final long compSize;
        final long uncompSize;
        final long localHeaderOffset;

        CdEntry(byte[] nameBytes, int method, int dosTime, int dosDate,
                long crc, long compSize, long uncompSize, long localHeaderOffset) {
            this.nameBytes = nameBytes;
            this.method = method;
            this.dosTime = dosTime;
            this.dosDate = dosDate;
            this.crc = crc;
            this.compSize = compSize;
            this.uncompSize = uncompSize;
            this.localHeaderOffset = localHeaderOffset;
        }
    }

    private ApkCloner() {
    }

    static Intent buildApkPickerIntent() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return intent;
    }

    static void showSourceDialog(final Activity activity, final int pickRequestCode,
                                 final OnCompleteListener listener) {
        if (activity == null || activity.isFinishing()) return;
        lastPickRequestCode = pickRequestCode;
        final String[] options = {
                "From Storage (.apk)",
                "From Installed Apps"
        };
        new AlertDialog.Builder(activity)
                .setTitle("Clone APK")
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            openStoragePicker(activity, pickRequestCode, listener);
                        } else {
                            showInstalledAppsPicker(activity, listener);
                        }
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private static void openStoragePicker(final Activity activity, final int pickRequestCode,
                                          final OnCompleteListener listener) {
        lastSourceMode = SOURCE_STORAGE;
        lastPickRequestCode = pickRequestCode;
        LocalFilePicker.showPackages(activity, "Select APK to Clone", new String[]{".apk"},
                new LocalFilePicker.OnFilePickedListener() {
                    @Override
                    public void onFilePicked(File file, boolean isTempCopy) {
                        showCloneDialog(activity, null, file.getAbsolutePath(), listener);
                    }
                });
    }

    private static void showInstalledAppsPicker(final Activity activity, final OnCompleteListener listener) {
        lastSourceMode = SOURCE_INSTALLED;
        final PackageManager pm = activity.getPackageManager();
        final List<ApplicationInfo> candidates = new ArrayList<>();
        String selfPkg = activity.getPackageName();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            if (ai.packageName == null || ai.packageName.equals(selfPkg)) continue;
            if (isBlacklistedPackage(ai.packageName)) continue;
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
            if (!ai.enabled) continue;
            boolean isGame = (Build.VERSION.SDK_INT >= 26 && ai.category == ApplicationInfo.CATEGORY_GAME)
                    || (ai.flags & ApplicationInfo.FLAG_IS_GAME) != 0;
            boolean isSocial = (Build.VERSION.SDK_INT >= 26 && ai.category == ApplicationInfo.CATEGORY_SOCIAL);
            if (!isGame && !isSocial) continue;
            if (ai.sourceDir == null || !new File(ai.sourceDir).exists()) continue;
            candidates.add(ai);
        }
        if (candidates.isEmpty()) {
            Toast.makeText(activity, "No game or social apps installed", Toast.LENGTH_SHORT).show();
            return;
        }
        Collections.sort(candidates, new Comparator<ApplicationInfo>() {
            @Override
            public int compare(ApplicationInfo a, ApplicationInfo b) {
                String la = String.valueOf(a.loadLabel(pm));
                String lb = String.valueOf(b.loadLabel(pm));
                return la.compareToIgnoreCase(lb);
            }
        });

        android.widget.ArrayAdapter<ApplicationInfo> adapter =
                new android.widget.ArrayAdapter<ApplicationInfo>(activity, 0, candidates) {
                    @Override
                    public View getView(int position, View convertView, android.view.ViewGroup parent) {
                        android.widget.LinearLayout row;
                        android.widget.ImageView iv;
                        android.widget.LinearLayout textCol;
                        TextView tvName;
                        TextView tvPkg;
                        TextView tvBadge;
                        float d = activity.getResources().getDisplayMetrics().density;
                        if (convertView instanceof android.widget.LinearLayout) {
                            row = (android.widget.LinearLayout) convertView;
                            iv = (android.widget.ImageView) row.getChildAt(0);
                            textCol = (android.widget.LinearLayout) row.getChildAt(1);
                            tvName = (TextView) textCol.getChildAt(0);
                            tvPkg = (TextView) textCol.getChildAt(1);
                            tvBadge = (TextView) row.getChildAt(2);
                        } else {
                            row = new android.widget.LinearLayout(activity);
                            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
                            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                            int ph = (int) (18 * d);
                            int pv = (int) (9 * d);
                            row.setPadding(ph, pv, ph, pv);

                            iv = new android.widget.ImageView(activity);
                            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                            android.widget.LinearLayout.LayoutParams ilp =
                                    new android.widget.LinearLayout.LayoutParams((int) (36 * d), (int) (36 * d));
                            row.addView(iv, ilp);

                            textCol = new android.widget.LinearLayout(activity);
                            textCol.setOrientation(android.widget.LinearLayout.VERTICAL);
                            android.widget.LinearLayout.LayoutParams tlp =
                                    new android.widget.LinearLayout.LayoutParams(0,
                                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                            tlp.leftMargin = (int) (12 * d);

                            tvName = new TextView(activity);
                            tvName.setTextColor(Color.parseColor("#F3F4F6"));
                            tvName.setTextSize(14f);
                            tvName.setSingleLine(true);
                            tvName.setEllipsize(android.text.TextUtils.TruncateAt.END);
                            textCol.addView(tvName);

                            tvPkg = new TextView(activity);
                            tvPkg.setTextColor(Color.parseColor("#8A909E"));
                            tvPkg.setTextSize(11.5f);
                            tvPkg.setSingleLine(true);
                            tvPkg.setEllipsize(android.text.TextUtils.TruncateAt.END);
                            textCol.addView(tvPkg);

                            row.addView(textCol, tlp);

                            tvBadge = new TextView(activity);
                            tvBadge.setTextColor(Color.parseColor("#F59E0B"));
                            tvBadge.setTextSize(11f);
                            tvBadge.setPadding((int) (8 * d), 0, 0, 0);
                            row.addView(tvBadge);
                        }
                        ApplicationInfo ai = candidates.get(position);
                        try {
                            iv.setImageDrawable(ai.loadIcon(pm));
                        } catch (Throwable ignored) {
                            iv.setImageResource(R.drawable.ic_nav_apps);
                        }
                        CharSequence lbl = ai.loadLabel(pm);
                        tvName.setText((lbl != null && lbl.length() > 0) ? lbl.toString() : "App");
                        tvPkg.setText(ai.packageName);
                        boolean isSplit = (ai.splitSourceDirs != null && ai.splitSourceDirs.length > 0);
                        tvBadge.setText(isSplit ? "Split APK" : "");
                        tvBadge.setVisibility(isSplit ? View.VISIBLE : View.GONE);
                        return row;
                    }
                };

        new AlertDialog.Builder(activity)
                .setTitle("Select App to Clone")
                .setAdapter(adapter, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        ApplicationInfo ai = candidates.get(which);
                        boolean isSplit = (ai.splitSourceDirs != null && ai.splitSourceDirs.length > 0);
                        if (isSplit) {
                            Toast.makeText(activity,
                                    "Split APK app cannot be cloned directly — use a standalone .apk file",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        showCloneDialog(activity, null, ai.sourceDir, listener);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    static void showCloneDialog(final Activity activity, final Uri sourceUri,
                                final String sourcePath, final OnCompleteListener listener) {
        if (activity == null || (sourceUri == null && sourcePath == null)) return;

        final View view = LayoutInflater.from(activity).inflate(R.layout.dialog_clone, null);
        final TextView tvTitle = view.findViewById(R.id.tv_clone_title);
        final TextView tvSub = view.findViewById(R.id.tv_clone_subtitle);
        final View layoutInfo = view.findViewById(R.id.layout_clone_info);
        final TextView tvDetails = view.findViewById(R.id.tv_clone_details);
        final TextView tvProt = view.findViewById(R.id.tv_clone_protection);
        final TextView tvAbi = view.findViewById(R.id.tv_clone_abi);
        final View layoutFields = view.findViewById(R.id.layout_clone_fields);
        final EditText etPkg = view.findViewById(R.id.et_clone_pkg);
        final EditText etLabel = view.findViewById(R.id.et_clone_label);
        final View layoutProgress = view.findViewById(R.id.layout_clone_progress);
        final ProgressBar pb = view.findViewById(R.id.pb_clone);
        final TextView tvStatus = view.findViewById(R.id.tv_clone_status);
        final Button btnCancel = view.findViewById(R.id.btn_clone_cancel);
        final Button btnSave = view.findViewById(R.id.btn_clone_save);
        final Button btnInstall = view.findViewById(R.id.btn_clone_install);

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(view)
                .setCancelable(false)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        final boolean[] cancelled = {false};
        final boolean[] working = {false};
        final CloneSummary[] summaryHolder = {null};
        final File[] stagedSourceHolder = {null};

        btnCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cancelled[0] = true;
                cleanupTempFile(stagedSourceHolder[0]);
                dialog.dismiss();
            }
        });

        dialog.show();
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int targetW = Math.min(Math.max(0, dm.widthPixels - (int) (28 * dm.density)), (int) (400 * dm.density));
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(targetW, WindowManager.LayoutParams.WRAP_CONTENT);
        }

        // Inspect source APK in background
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                File apkFile;
                boolean staged = false;
                try {
                    if (sourcePath != null) {
                        apkFile = new File(sourcePath);
                    } else {
                        apkFile = stageUriToTemp(activity, sourceUri);
                        staged = true;
                        stagedSourceHolder[0] = apkFile;
                    }
                    final CloneSummary info = inspectApk(activity, apkFile, sourceUri);
                    if (cancelled[0] && staged) {
                        cleanupTempFile(apkFile);
                        return;
                    }
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cancelled[0] || activity.isFinishing()) return;
                            summaryHolder[0] = info;
                            layoutProgress.setVisibility(View.GONE);
                            layoutInfo.setVisibility(View.VISIBLE);
                            tvSub.setText(info.fileName != null ? info.fileName : "APK");

                            if (info.error != null) {
                                tvDetails.setText(info.error);
                                tvProt.setVisibility(View.GONE);
                                tvAbi.setText("Cannot clone this file");
                                tvAbi.setTextColor(Color.parseColor("#EF4444"));
                                btnCancel.setText("Close");
                                return;
                            }

                            tvTitle.setText("Clone " + (info.sourceLabel != null ? info.sourceLabel : "APK"));
                            StringBuilder details = new StringBuilder();
                            details.append("Original: ").append(info.packageName);
                            if (info.versionName != null && !info.versionName.isEmpty()) {
                                details.append(" (v").append(info.versionName).append(")");
                            }
                            details.append("\nSize: ").append(XapkInstaller.formatBytes(info.totalBytes));
                            details.append("  •  Unique V2 Signature");
                            tvDetails.setText(details.toString());

                            if (info.protection != null) {
                                tvProt.setText("Protection: Detected (" + info.protection + ")");
                                tvProt.setTextColor(Color.parseColor("#EF4444"));
                            } else {
                                tvProt.setText("Protection: No Detected");
                                tvProt.setTextColor(Color.parseColor("#2ECC71"));
                            }

                            if (!info.abiCompatible) {
                                tvAbi.setText("Incompatible ABI (" + info.packageAbis
                                        + ") — device supports " + info.deviceAbis);
                                tvAbi.setTextColor(Color.parseColor("#EF4444"));
                                btnCancel.setText("Close");
                                btnInstall.setText("Incompatible");
                                return;
                            }
                            tvAbi.setText("ABI: " + (info.packageAbis != null ? info.packageAbis : "universal / no native libs"));
                            tvAbi.setTextColor(Color.parseColor("#8A909E"));

                            layoutFields.setVisibility(View.VISIBLE);
                            etPkg.setText(suggestPackageName(activity, info.packageName));
                            etLabel.setText(info.sourceLabel != null ? info.sourceLabel : "");

                            btnSave.setEnabled(true);
                            btnSave.setAlpha(1f);
                            btnInstall.setEnabled(true);
                            btnInstall.setAlpha(1f);
                        }
                    });
                } catch (final Throwable t) {
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cancelled[0] || activity.isFinishing()) return;
                            layoutProgress.setVisibility(View.GONE);
                            layoutInfo.setVisibility(View.VISIBLE);
                            tvDetails.setText("Failed to read APK: " + safeMsg(t));
                            tvProt.setVisibility(View.GONE);
                            tvAbi.setVisibility(View.GONE);
                            btnCancel.setText("Close");
                        }
                    });
                }
            }
        });

        View.OnClickListener startAction = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final boolean saveOnly = (v.getId() == R.id.btn_clone_save);
                final CloneSummary info = summaryHolder[0];
                if (info == null || working[0]) return;

                final String newPkg = etPkg.getText().toString().trim();
                final String newLabel = etLabel.getText().toString().trim();
                if (!isValidPackageName(newPkg)) {
                    Toast.makeText(activity, "Invalid package name (e.g. com.example.app2)", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (newPkg.equals(info.packageName)) {
                    Toast.makeText(activity, "New package name must differ from original", Toast.LENGTH_SHORT).show();
                    return;
                }

                working[0] = true;
                btnCancel.setEnabled(false);
                btnCancel.setAlpha(0.5f);
                btnSave.setEnabled(false);
                btnSave.setAlpha(0.5f);
                btnInstall.setEnabled(false);
                btnInstall.setAlpha(0.5f);
                etPkg.setEnabled(false);
                etLabel.setEnabled(false);
                layoutProgress.setVisibility(View.VISIBLE);
                pb.setIndeterminate(true);
                tvStatus.setText("Preparing clone...");

                final String labelArg = (!newLabel.isEmpty() && !newLabel.equals(info.sourceLabel)) ? newLabel : null;
                EXECUTOR.execute(new Runnable() {
                    @Override
                    public void run() {
                        File srcFile = (sourcePath != null) ? new File(sourcePath) : stagedSourceHolder[0];
                        File unsignedOut = new File(activity.getCacheDir(), "clone_unsigned_" + System.currentTimeMillis() + ".apk");
                        File signedOut = new File(activity.getCacheDir(), "clone_signed_" + System.currentTimeMillis() + ".apk");
                        String err = null;
                        String okMsg = null;
                        final String folderName = sanitizeFolderName(info.sourceLabel);
                        try {
                            cloneAndSign(activity, srcFile, unsignedOut, signedOut,
                                    info.packageName, newPkg, labelArg, info.isGame, pb, tvStatus);
                            cleanupTempFile(unsignedOut);

                            if (saveOnly) {
                                updateProgress(pb, tvStatus, 0, true, "Saving to Download/" + folderName + "...");
                                String savedTo = saveApkToDownloads(activity, signedOut, folderName, newPkg + ".apk");
                                okMsg = "Saved to " + savedTo;
                            } else if (info.hasRoot) {
                                updateProgress(pb, tvStatus, 0, true, "Installing (root)...");
                                RootInstaller.InstallResult res = RootInstaller.installSilent(signedOut);
                                if (!res.success) {
                                    err = XapkInstaller.formatInstallError(res.message);
                                } else {
                                    recordCloneFolder(activity, folderName, info.packageName, newPkg, true);
                                    okMsg = "Installed " + newPkg + " (folder: " + folderName + ")";
                                }
                            } else {
                                updateProgress(pb, tvStatus, 0, true, "Opening installer...");
                                recordCloneFolder(activity, folderName, info.packageName, newPkg, false);
                                err = installSignedViaSession(activity, signedOut, newPkg);
                                if (err == null) {
                                    okMsg = "Opening system installer...";
                                }
                            }
                        } catch (Throwable t) {
                            err = XapkInstaller.formatInstallError(safeMsg(t));
                        } finally {
                            cleanupTempFile(unsignedOut);
                            cleanupTempFile(signedOut);
                            cleanupTempFile(stagedSourceHolder[0]);
                            stagedSourceHolder[0] = null;
                        }

                        final boolean success = (err == null);
                        final String toastMsg = success ? okMsg : ("Clone failed: " + err);
                        MAIN.post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    dialog.dismiss();
                                } catch (Exception ignored) {
                                }
                                Toast.makeText(activity, toastMsg, Toast.LENGTH_LONG).show();
                                if (listener != null) {
                                    listener.onComplete(success);
                                }
                                boolean alive = !activity.isFinishing()
                                        && (Build.VERSION.SDK_INT < 17 || !activity.isDestroyed());
                                if (alive && success) {
                                    if (lastSourceMode == SOURCE_INSTALLED) {
                                        showInstalledAppsPicker(activity, listener);
                                    } else {
                                        openStoragePicker(activity, lastPickRequestCode, listener);
                                    }
                                }
                            }
                        });
                    }
                });
            }
        };

        btnSave.setOnClickListener(startAction);
        btnInstall.setOnClickListener(startAction);
    }

    private static CloneSummary inspectApk(Activity activity, File apkFile, Uri sourceUri) {
        CloneSummary info = new CloneSummary();
        info.hasRoot = RootInstaller.checkRootIfAllowed(activity);
        info.totalBytes = apkFile.length();
        info.fileName = (sourceUri != null) ? queryDisplayName(activity, sourceUri) : apkFile.getName();

        String[] deviceAbis = XapkInstaller.getDeviceAbis();
        info.deviceAbis = XapkInstaller.joinStrings(deviceAbis);
        Set<String> deviceAbiSet = new HashSet<>(Arrays.asList(deviceAbis));

        ZipFile zf = null;
        try {
            zf = new ZipFile(apkFile);
            boolean hasManifest = false;
            boolean hasDex = false;
            boolean hasNestedApk = false;
            Set<String> embeddedAbis = new LinkedHashSet<>();

            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String name = e.getName();
                if (name == null) continue;
                String low = name.toLowerCase(Locale.US);
                if ("androidmanifest.xml".equals(low)) {
                    hasManifest = true;
                } else if (low.endsWith(".dex") && !low.contains("/")) {
                    hasDex = true;
                } else if (low.endsWith(".apk") && !low.contains("/")) {
                    hasNestedApk = true;
                } else if (low.startsWith("lib/") && low.endsWith(".so") && !XapkInstaller.isPlaceholderLib(low, e.getSize())) {
                    String abi = XapkInstaller.extractLibAbi(low);
                    if (abi != null) embeddedAbis.add(abi);
                }
            }

            if (hasNestedApk && !hasManifest) {
                info.error = "This is a split bundle (.xapk/.apkm), not a standalone .apk.";
                return info;
            }
            if (!hasManifest || !hasDex) {
                info.error = "Not a valid standalone Android APK.";
                return info;
            }

            info.protection = detectProtection(zf);

            if (!embeddedAbis.isEmpty()) {
                info.packageAbis = XapkInstaller.joinStrings(embeddedAbis.toArray(new String[0]));
                boolean matches = false;
                for (String a : embeddedAbis) {
                    if (deviceAbiSet.contains(a)) {
                        matches = true;
                        break;
                    }
                }
                info.abiCompatible = matches;
            }

            PackageManager pm = activity.getPackageManager();
            PackageInfo pi = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
            if (pi == null || pi.packageName == null || pi.packageName.isEmpty()) {
                info.error = "Unable to read package info from APK.";
                return info;
            }
            info.packageName = pi.packageName;
            if (isBlacklistedPackage(info.packageName)) {
                info.error = "Cloning com.cikuya.* apps is disabled.";
                return info;
            }
            info.versionName = pi.versionName;
            if (pi.applicationInfo != null) {
                pi.applicationInfo.sourceDir = apkFile.getAbsolutePath();
                pi.applicationInfo.publicSourceDir = apkFile.getAbsolutePath();
                CharSequence lbl = pi.applicationInfo.loadLabel(pm);
                info.sourceLabel = (lbl != null && lbl.length() > 0) ? lbl.toString() : pi.packageName;
                info.isGame = isGameApp(pi.applicationInfo, info.packageName);
            } else {
                info.sourceLabel = pi.packageName;
                info.isGame = isGamePackage(info.packageName);
            }
        } catch (Throwable t) {
            info.error = "Invalid APK: " + safeMsg(t);
        } finally {
            closeQuietly(zf);
        }
        return info;
    }

    private static String detectProtection(ZipFile zf) {
        Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            String n = en.nextElement().getName();
            if (n == null) continue;
            String low = n.toLowerCase(Locale.US);
            if (low.contains("libjiagu") || low.contains(".jgapp")) return "360 Jiagu";
            if (low.contains("libshella") || low.contains("libtup") || low.contains("mix.dex")) return "Tencent Legu";
            if (low.contains("libsecexe") || low.contains("libsecmain") || low.contains("libdexhelper")) return "Bangcle / SecNeo";
            if (low.contains("libexec.so") || low.contains("libexecmain.so") || low.contains("ijm_lib")) return "Ijiami";
            if (low.contains("libchaosvmp") || low.contains("libddog") || low.contains("libfdog")) return "Naga Protector";
            if (low.contains("libbaiduprotect")) return "Baidu Protect";
            if (low.contains("libmobisec") || low.contains("libsgmain")) return "Alibaba Security";
            if (low.contains("libpairipcore")) return "Google PairIP";
            if (low.contains("libcovault") || low.contains("libdemolisher")) return "DexProtector / Arxan";
        }
        return null;
    }

    private static void cloneAndSign(Activity activity, File srcApk, File unsignedOut, File signedOut,
                                     String oldPkg, String newPkg, String newLabel, boolean forceLandscape,
                                     ProgressBar pb, TextView tvStatus) throws Exception {
        ZipFile zf = null;
        FileOutputStream fos = null;
        try {
            zf = new ZipFile(srcApk);
            int totalEntries = zf.size();
            updateProgress(pb, tvStatus, 0, false, "Patching & packing APK...");

            fos = new FileOutputStream(unsignedOut);
            List<CdEntry> cdEntries = new ArrayList<>(totalEntries);
            long offset = 0L;
            int done = 0;
            byte[] buf = new byte[BUF_SIZE];

            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                done++;
                if (e.isDirectory()) continue;
                String name = e.getName();
                if (name == null) continue;
                String upper = name.toUpperCase(Locale.US);
                // Strip old v1 signature artifacts
                if (upper.startsWith("META-INF/")
                        && (upper.equals("META-INF/MANIFEST.MF")
                        || upper.endsWith(".SF")
                        || upper.endsWith(".RSA")
                        || upper.endsWith(".DSA")
                        || upper.endsWith(".EC"))) {
                    continue;
                }

                byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
                int method = e.getMethod();
                byte[] overrideData = null;

                if ("AndroidManifest.xml".equals(name)) {
                    byte[] raw = readEntryBytes(zf, e);
                    overrideData = AxmlPatcher.patchManifest(raw, oldPkg, newPkg, newLabel, forceLandscape);
                    method = ZipEntry.DEFLATED;
                } else if ("resources.arsc".equals(name)) {
                    byte[] raw = readEntryBytes(zf, e);
                    overrideData = ArscPatcher.patchPackageName(raw, oldPkg, newPkg);
                    method = ZipEntry.STORED; // Must remain STORED & 4-byte aligned (Android 11+)
                }

                long crc;
                long uncompSize;
                long compSize;
                byte[] payload;
                File payloadTemp = null;
                boolean streamDirect = false;

                if (overrideData != null) {
                    uncompSize = overrideData.length;
                    crc = crc32(overrideData);
                    if (method == ZipEntry.STORED) {
                        payload = overrideData;
                        compSize = uncompSize;
                    } else {
                        payload = deflateBytes(overrideData);
                        compSize = payload.length;
                    }
                } else if (method == ZipEntry.STORED && e.getSize() >= 0 && e.getCrc() >= 0) {
                    uncompSize = e.getSize();
                    compSize = e.getSize();
                    crc = e.getCrc();
                    payload = null;
                    streamDirect = true;
                } else {
                    // Re-deflate to avoid relying on data descriptors
                    method = ZipEntry.DEFLATED;
                    payloadTemp = new File(activity.getCacheDir(), "ce_" + done + ".tmp");
                    long[] stats = deflateEntryToTemp(zf, e, payloadTemp, buf);
                    uncompSize = stats[0];
                    crc = stats[1];
                    compSize = payloadTemp.length();
                    payload = null;
                }

                // Zipalign padding for STORED entries (4B for resources.arsc / general, 16KB for .so)
                int align = 1;
                if (method == ZipEntry.STORED) {
                    String low = name.toLowerCase(Locale.US);
                    align = (low.startsWith("lib/") && low.endsWith(".so")) ? PAGE_ALIGN_SO : 4;
                }
                int headerLenWithoutExtra = 30 + nameBytes.length;
                int extraLen = 0;
                if (align > 1) {
                    long dataStart = offset + headerLenWithoutExtra;
                    int rem = (int) (dataStart % align);
                    if (rem != 0) {
                        extraLen = align - rem;
                    }
                }

                long localHeaderOffset = offset;
                byte[] lfh = buildLocalHeader(nameBytes, method, 0, 0x0021, crc, compSize, uncompSize, extraLen);
                fos.write(lfh);
                offset += lfh.length;

                if (payload != null) {
                    fos.write(payload);
                    offset += payload.length;
                } else if (streamDirect) {
                    InputStream eis = zf.getInputStream(e);
                    try {
                        int n;
                        while ((n = eis.read(buf)) > 0) {
                            fos.write(buf, 0, n);
                            offset += n;
                        }
                    } finally {
                        closeQuietly(eis);
                    }
                } else if (payloadTemp != null) {
                    FileInputStream pis = new FileInputStream(payloadTemp);
                    try {
                        int n;
                        while ((n = pis.read(buf)) > 0) {
                            fos.write(buf, 0, n);
                            offset += n;
                        }
                    } finally {
                        closeQuietly(pis);
                        payloadTemp.delete();
                    }
                }

                cdEntries.add(new CdEntry(nameBytes, method, 0, 0x0021, crc, compSize, uncompSize, localHeaderOffset));

                if (done % 25 == 0 || done == totalEntries) {
                    int pct = Math.min(85, (done * 85) / Math.max(1, totalEntries));
                    updateProgress(pb, tvStatus, pct, false, "Patching & packing... " + pct + "%");
                }
            }

            long cdOffset = offset;
            ByteArrayOutputStream cdBos = new ByteArrayOutputStream();
            for (CdEntry c : cdEntries) {
                cdBos.write(buildCentralHeader(c));
            }
            byte[] cdBytes = cdBos.toByteArray();
            fos.write(cdBytes);
            fos.write(buildEocd(cdEntries.size(), cdBytes.length, cdOffset));
            fos.flush();
            closeQuietly(fos);
            fos = null;
            closeQuietly(zf);
            zf = null;

            updateProgress(pb, tvStatus, 90, true, "Signing (unique V2 key)...");
            ApkSignerV2.SigningIdentity id = ApkSignerV2.loadOrCreateIdentity(activity);
            ApkSignerV2.signV2(unsignedOut, signedOut, id);
        } finally {
            closeQuietly(fos);
            closeQuietly(zf);
        }
    }

    private static boolean isGameApp(ApplicationInfo ai, String pkg) {
        if (ai != null) {
            if (Build.VERSION.SDK_INT >= 26 && ai.category == ApplicationInfo.CATEGORY_GAME) {
                return true;
            }
            if ((ai.flags & ApplicationInfo.FLAG_IS_GAME) != 0) {
                return true;
            }
        }
        return isGamePackage(pkg);
    }

    private static boolean isGamePackage(String pkg) {
        if (pkg == null) return false;
        String low = pkg.toLowerCase(Locale.US);
        return low.startsWith("com.roblox.")
                || low.startsWith("com.mojang.")
                || low.startsWith("com.tencent.ig")
                || low.startsWith("com.dts.freefire")
                || low.startsWith("com.supercell.")
                || low.startsWith("com.mihoyo.")
                || low.startsWith("com.hoyoverse.")
                || low.startsWith("com.mobile.legends")
                || low.startsWith("com.ea.game")
                || low.startsWith("com.gameloft.")
                || low.startsWith("com.activision.")
                || low.startsWith("com.epicgames.")
                || low.startsWith("com.innersloth.")
                || low.startsWith("com.kiloo.")
                || low.startsWith("com.sybo.")
                || low.startsWith("jp.konami.");
    }

    private static String sanitizeFolderName(String raw) {
        if (raw == null) return "Clones";
        String cleaned = raw.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]+", " ").trim();
        cleaned = cleaned.replaceAll("\\s+", " ");
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) return "Clones";
        if (cleaned.length() > 40) cleaned = cleaned.substring(0, 40).trim();
        return cleaned;
    }

    private static void recordCloneFolder(Context context, String folderName,
                                          String masterPkg, String clonedPkg, boolean useRoot) {
        if (folderName == null || folderName.isEmpty() || !isValidPackageName(clonedPkg)) return;
        try {
            String raw = android.provider.Settings.Global.getString(
                    context.getContentResolver(), GLOBAL_KEY_CLONE_FOLDERS);
            org.json.JSONObject root = (raw != null && !raw.trim().isEmpty())
                    ? new org.json.JSONObject(raw) : new org.json.JSONObject();
            org.json.JSONArray arr = root.optJSONArray(folderName);
            if (arr == null) arr = new org.json.JSONArray();
            if (isValidPackageName(masterPkg)) addUniqueToJsonArray(arr, masterPkg);
            addUniqueToJsonArray(arr, clonedPkg);
            root.put(folderName, arr);
            String jsonStr = root.toString();
            if (useRoot) {
                RootInstaller.runShell("settings put global " + GLOBAL_KEY_CLONE_FOLDERS + " '"
                        + jsonStr.replace("'", "'\\''") + "'");
            } else if (DisplayHelper.hasWriteSecureSettings(context)) {
                android.provider.Settings.Global.putString(
                        context.getContentResolver(), GLOBAL_KEY_CLONE_FOLDERS, jsonStr);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void addUniqueToJsonArray(org.json.JSONArray arr, String value) {
        for (int i = 0; i < arr.length(); i++) {
            if (value.equals(arr.optString(i))) return;
        }
        arr.put(value);
    }

    private static String saveApkToDownloads(Activity activity, File signedApk,
                                             String folderName, String fileName) throws Exception {
        String safeFolder = sanitizeFolderName(folderName);
        String relPath = Environment.DIRECTORY_DOWNLOADS + "/" + safeFolder;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, relPath);
            Uri uri = activity.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri != null) {
                OutputStream os = null;
                FileInputStream fis = null;
                try {
                    os = activity.getContentResolver().openOutputStream(uri);
                    fis = new FileInputStream(signedApk);
                    byte[] buf = new byte[BUF_SIZE];
                    int n;
                    while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
                    os.flush();
                    return "Download/" + safeFolder + "/" + fileName;
                } finally {
                    closeQuietly(os);
                    closeQuietly(fis);
                }
            }
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), safeFolder);
        if (!dir.exists()) dir.mkdirs();
        File dst = new File(dir, fileName);
        if (RootInstaller.checkRootIfAllowed(activity)) {
            String cmd = "mkdir -p '" + dir.getAbsolutePath().replace("'", "'\\''") + "' && cp '"
                    + signedApk.getAbsolutePath().replace("'", "'\\''") + "' '"
                    + dst.getAbsolutePath().replace("'", "'\\''") + "' && chmod 644 '"
                    + dst.getAbsolutePath().replace("'", "'\\''") + "'";
            RootInstaller.InstallResult res = RootInstaller.runShell(cmd);
            if (res.success) return "Download/" + safeFolder + "/" + fileName;
        }
        FileOutputStream os = new FileOutputStream(dst);
        FileInputStream fis = new FileInputStream(signedApk);
        try {
            byte[] buf = new byte[BUF_SIZE];
            int n;
            while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
            os.flush();
        } finally {
            closeQuietly(os);
            closeQuietly(fis);
        }
        return "Download/" + safeFolder + "/" + fileName;
    }

    private static String installSignedViaSession(Activity activity, File apkFile, String packageName) {
        PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
        PackageInstaller.Session session = null;
        int sid = -1;
        try {
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(packageName);
            sid = installer.createSession(params);
            session = installer.openSession(sid);
            OutputStream out = session.openWrite("base.apk", 0, apkFile.length());
            FileInputStream in = new FileInputStream(apkFile);
            try {
                byte[] buf = new byte[BUF_SIZE];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
            } finally {
                closeQuietly(out);
                closeQuietly(in);
            }
            Intent cb = new Intent(activity, PackageInstallReceiver.class);
            cb.setAction(PackageInstallReceiver.ACTION_INSTALL_RESULT);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(activity, sid, cb, flags);
            session.commit(pi.getIntentSender());
            session.close();
            session = null;
            return null;
        } catch (Throwable t) {
            if (session != null) {
                try { session.abandon(); } catch (Throwable ignored) {}
            } else if (sid >= 0) {
                try { installer.abandonSession(sid); } catch (Throwable ignored) {}
            }
            return safeMsg(t);
        }
    }

    private static String suggestPackageName(Context context, String oldPkg) {
        PackageManager pm = context.getPackageManager();
        String base = oldPkg;
        int lastIdx = base.length() - 1;
        char last = base.charAt(lastIdx);
        for (int step = 1; step <= 26; step++) {
            char next;
            if (last >= 'a' && last <= 'z') {
                next = (char) ('a' + ((last - 'a' + step) % 26));
            } else if (last >= '0' && last <= '9') {
                next = (char) ('0' + ((last - '0' + step) % 10));
            } else {
                next = (char) ('a' + ((step - 1) % 26));
            }
            String candidate = base.substring(0, lastIdx) + next;
            if (!candidate.equals(oldPkg) && !isInstalled(pm, candidate)) {
                return candidate;
            }
        }
        for (int i = 2; i < 100; i++) {
            String candidate = base + i;
            if (!isInstalled(pm, candidate)) return candidate;
        }
        return base + "_clone";
    }

    private static boolean isInstalled(PackageManager pm, String pkg) {
        try {
            pm.getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private static boolean isValidPackageName(String pkg) {
        return pkg != null && pkg.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+");
    }

    private static File stageUriToTemp(Activity activity, Uri uri) throws Exception {
        File tmp = new File(activity.getCacheDir(), "clone_src_" + System.currentTimeMillis() + ".apk");
        InputStream in = activity.getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("Unable to open selected file");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            byte[] buf = new byte[BUF_SIZE];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            closeQuietly(out);
            closeQuietly(in);
        }
        return tmp;
    }

    private static String queryDisplayName(Activity activity, Uri uri) {
        Cursor c = null;
        try {
            c = activity.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0 && !c.isNull(i)) return c.getString(i);
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        return uri.getLastPathSegment();
    }

    private static final int MAX_METADATA_ENTRY_BYTES = 64 * 1024 * 1024;

    private static byte[] readEntryBytes(ZipFile zf, ZipEntry e) throws Exception {
        InputStream is = zf.getInputStream(e);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try {
            byte[] buf = new byte[BUF_SIZE];
            int total = 0;
            int n;
            while ((n = is.read(buf)) > 0) {
                total += n;
                if (total > MAX_METADATA_ENTRY_BYTES) {
                    throw new SecurityException("APK metadata entry exceeds 64 MB limit");
                }
                bos.write(buf, 0, n);
            }
        } finally {
            closeQuietly(is);
        }
        return bos.toByteArray();
    }

    private static long crc32(byte[] data) {
        CRC32 c = new CRC32();
        c.update(data);
        return c.getValue();
    }

    private static byte[] deflateBytes(byte[] data) {
        Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        d.setInput(data);
        d.finish();
        ByteArrayOutputStream bos = new ByteArrayOutputStream(data.length / 2);
        byte[] buf = new byte[BUF_SIZE];
        while (!d.finished()) {
            int n = d.deflate(buf);
            bos.write(buf, 0, n);
        }
        d.end();
        return bos.toByteArray();
    }

    private static long[] deflateEntryToTemp(ZipFile zf, ZipEntry e, File outFile, byte[] buf) throws Exception {
        InputStream is = new BufferedInputStream(zf.getInputStream(e), BUF_SIZE);
        FileOutputStream fos = new FileOutputStream(outFile);
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        CRC32 crc = new CRC32();
        long uncomp = 0;
        byte[] outBuf = new byte[BUF_SIZE];
        try {
            int n;
            while ((n = is.read(buf)) > 0) {
                crc.update(buf, 0, n);
                uncomp += n;
                deflater.setInput(buf, 0, n);
                while (!deflater.needsInput()) {
                    int dn = deflater.deflate(outBuf);
                    if (dn > 0) fos.write(outBuf, 0, dn);
                }
            }
            deflater.finish();
            while (!deflater.finished()) {
                int dn = deflater.deflate(outBuf);
                if (dn > 0) fos.write(outBuf, 0, dn);
            }
            fos.flush();
        } finally {
            deflater.end();
            closeQuietly(fos);
            closeQuietly(is);
        }
        return new long[]{uncomp, crc.getValue()};
    }

    private static byte[] buildLocalHeader(byte[] nameBytes, int method, int dosTime, int dosDate,
                                           long crc, long compSize, long uncompSize, int extraLen) {
        ByteBuffer bb = ByteBuffer.allocate(30 + nameBytes.length + extraLen).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0x04034b50);
        bb.putShort((short) 20);
        bb.putShort((short) 0x0800); // UTF-8 filename flag, no data descriptor
        bb.putShort((short) method);
        bb.putShort((short) dosTime);
        bb.putShort((short) dosDate);
        bb.putInt((int) crc);
        bb.putInt((int) compSize);
        bb.putInt((int) uncompSize);
        bb.putShort((short) nameBytes.length);
        bb.putShort((short) extraLen);
        bb.put(nameBytes);
        return bb.array();
    }

    private static byte[] buildCentralHeader(CdEntry c) {
        ByteBuffer bb = ByteBuffer.allocate(46 + c.nameBytes.length).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0x02014b50);
        bb.putShort((short) 20);
        bb.putShort((short) 20);
        bb.putShort((short) 0x0800); // UTF-8
        bb.putShort((short) c.method);
        bb.putShort((short) c.dosTime);
        bb.putShort((short) c.dosDate);
        bb.putInt((int) c.crc);
        bb.putInt((int) c.compSize);
        bb.putInt((int) c.uncompSize);
        bb.putShort((short) c.nameBytes.length);
        bb.putShort((short) 0); // extra len
        bb.putShort((short) 0); // comment len
        bb.putShort((short) 0); // disk start
        bb.putShort((short) 0); // internal attr
        bb.putInt(0);           // external attr
        bb.putInt((int) c.localHeaderOffset);
        bb.put(c.nameBytes);
        return bb.array();
    }

    private static byte[] buildEocd(int entryCount, long cdSize, long cdOffset) {
        ByteBuffer bb = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0x06054b50);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) entryCount);
        bb.putShort((short) entryCount);
        bb.putInt((int) cdSize);
        bb.putInt((int) cdOffset);
        bb.putShort((short) 0);
        return bb.array();
    }

    private static void updateProgress(final ProgressBar pb, final TextView tv,
                                       final int progress, final boolean indeterminate, final String text) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                pb.setIndeterminate(indeterminate);
                if (!indeterminate) pb.setProgress(progress);
                tv.setText(text);
            }
        });
    }

    private static String safeMsg(Throwable t) {
        return (t != null && t.getMessage() != null && !t.getMessage().isEmpty())
                ? t.getMessage()
                : (t != null ? t.getClass().getSimpleName() : "Unknown error");
    }

    private static void cleanupTempFile(File f) {
        if (f != null && f.exists()) {
            f.delete();
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
