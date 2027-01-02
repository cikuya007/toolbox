package com.cikuya.toolbox;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Built-in storage package picker & folder browser for emulators and cloud phones.
 * Avoids relying on DocumentsUI / ACTION_OPEN_DOCUMENT, detects both Internal Storage
 * and external SD cards, extracts real app icons from APKs/XAPKs, and supports root
 * fallback when storage permissions are restricted.
 */
final class LocalFilePicker {
    interface OnFilePickedListener {
        void onFilePicked(File file, boolean isTempCopy);
    }

    static final class StorageRoot {
        final String label;
        final String path;

        StorageRoot(String label, String path) {
            this.label = label;
            this.path = path;
        }
    }

    private static final class Entry {
        final String name;
        final String path;
        final String subtitle;
        final String badge;
        final boolean isDir;
        final boolean isParent;
        String resolvedLabel;
        Drawable cachedIcon;
        boolean iconAttempted;

        Entry(String name, String path, String subtitle, String badge,
              boolean isDir, boolean isParent) {
            this.name = name;
            this.path = path;
            this.subtitle = subtitle;
            this.badge = badge;
            this.isDir = isDir;
            this.isParent = isParent;
        }
    }

    static final int REQ_STORAGE_PERMISSION = 4103;
    private static final ExecutorService SCAN_EXEC = Executors.newSingleThreadExecutor();
    private static final ExecutorService ICON_EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Drawable> ICON_CACHE = new HashMap<>();
    private static final Map<String, String> LABEL_CACHE = new HashMap<>();
    private static Runnable activeReloadCallback = null;

    static boolean hasStoragePermission(Context context) {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        if (Build.VERSION.SDK_INT >= 23) {
            return context.checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE")
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    static void requestStoragePermission(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(i);
                return;
            } catch (Exception ignored) {
            }
            try {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Exception ignored) {
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            try {
                activity.requestPermissions(
                        new String[]{"android.permission.READ_EXTERNAL_STORAGE"},
                        REQ_STORAGE_PERMISSION);
            } catch (Exception ignored) {
            }
        }
    }

    static void notifyStoragePermissionChanged() {
        final Runnable cb = activeReloadCallback;
        if (cb != null) {
            MAIN.post(cb);
        }
    }

    private LocalFilePicker() {
    }

    /** Detects Internal Storage plus any mounted external SD card / removable volumes. */
    static List<StorageRoot> detectStorageRoots(Context context) {
        LinkedHashMap<String, StorageRoot> map = new LinkedHashMap<>();

        File primary = Environment.getExternalStorageDirectory();
        String primaryPath = (primary != null && primary.getAbsolutePath() != null)
                ? normalizePath(primary.getAbsolutePath()) : "/storage/emulated/0";
        addStorageRoot(map, "Internal", primaryPath);

        // 1) StorageManager volumes (API 24+)
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                StorageManager sm = (StorageManager) context.getSystemService(Context.STORAGE_SERVICE);
                if (sm != null) {
                    List<StorageVolume> volumes = sm.getStorageVolumes();
                    int sdIdx = 1;
                    for (StorageVolume v : volumes) {
                        if (v == null || v.isPrimary()) continue;
                        String state = v.getState();
                        if (!Environment.MEDIA_MOUNTED.equals(state)
                                && !Environment.MEDIA_MOUNTED_READ_ONLY.equals(state)) {
                            continue;
                        }
                        String vPath = null;
                        if (Build.VERSION.SDK_INT >= 30) {
                            File d = v.getDirectory();
                            if (d != null) vPath = d.getAbsolutePath();
                        }
                        if (vPath == null) {
                            String uuid = v.getUuid();
                            if (uuid != null && !uuid.isEmpty()) {
                                vPath = "/storage/" + uuid;
                            }
                        }
                        if (vPath != null && !vPath.isEmpty()) {
                            String norm = normalizePath(vPath);
                            if (!norm.equals(primaryPath) && !norm.equals("/storage/emulated/0")) {
                                String desc = null;
                                try {
                                    desc = v.getDescription(context);
                                } catch (Throwable ignored) {
                                }
                                String label = (desc != null && !desc.trim().isEmpty())
                                        ? desc.trim() : (sdIdx == 1 ? "SD Card" : "SD Card " + sdIdx);
                                sdIdx++;
                                addStorageRoot(map, label, norm);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 2) getExternalFilesDirs fallback (API 19+)
        try {
            File[] dirs = context.getExternalFilesDirs(null);
            if (dirs != null) {
                for (File d : dirs) {
                    if (d == null) continue;
                    String p = d.getAbsolutePath();
                    int idx = p.indexOf("/Android/");
                    if (idx > 0) {
                        String root = normalizePath(p.substring(0, idx));
                        if (!root.equals(primaryPath) && !root.equals("/storage/emulated/0")) {
                            String base = new File(root).getName();
                            addStorageRoot(map, "SD Card" + (base.isEmpty() ? "" : " (" + base + ")"), root);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 3) Direct /storage scan fallback
        try {
            File storageDir = new File("/storage");
            File[] entries = storageDir.listFiles();
            if (entries != null) {
                for (File f : entries) {
                    String name = f.getName();
                    if (name == null || name.isEmpty() || "emulated".equals(name) || "self".equals(name)) continue;
                    String norm = normalizePath(f.getAbsolutePath());
                    if (norm.equals(primaryPath)) continue;
                    if (f.isDirectory() && f.canRead()) {
                        addStorageRoot(map, "SD Card (" + name + ")", norm);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 4) Root shell /storage scan fallback (catches SD cards invisible to app sandbox)
        if (RootInstaller.checkRootIfAllowed(context)) {
            RootInstaller.InstallResult res = RootInstaller.runShell("ls -1 /storage 2>/dev/null");
            if (res.success && res.message != null) {
                for (String raw : res.message.split("\\r?\\n")) {
                    String name = raw.trim();
                    if (name.isEmpty() || "emulated".equals(name) || "self".equals(name)
                            || "sdcard0".equals(name)) {
                        continue;
                    }
                    String norm = normalizePath("/storage/" + name);
                    if (norm.equals(primaryPath)) continue;
                    addStorageRoot(map, "SD Card (" + name + ")", norm);
                }
            }
        }

        return new ArrayList<>(map.values());
    }

    private static void addStorageRoot(LinkedHashMap<String, StorageRoot> map,
                                       String label, String path) {
        String key = path;
        try {
            File f = new File(path);
            if (f.exists()) {
                key = normalizePath(f.getCanonicalPath());
            }
        } catch (Throwable ignored) {
        }
        if (map.containsKey(key)) return;
        for (StorageRoot existing : map.values()) {
            if (existing.path.equals(path)) return;
        }
        map.put(key, new StorageRoot(label, path));
    }

    /**
     * Opens a sleek dialog showing scanned APK/XAPK packages with real app icons,
     * storage switcher pills (Internal + detected SD Cards), and a Browse folder toggle.
     */
    static void showPackages(final Activity activity, final String title,
                             final String[] allowedExtensions, final OnFilePickedListener listener) {
        if (activity == null || activity.isFinishing()) return;

        final float d = activity.getResources().getDisplayMetrics().density;
        final List<StorageRoot> roots = new ArrayList<>();
        final int[] activeRootIdx = {0};
        final boolean[] browseMode = {false};
        final String[] currentDir = {""};
        final int[] loadSeq = {0};

        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        int ph = (int) (14 * d);
        container.setPadding(ph, (int) (8 * d), ph, (int) (4 * d));

        // Top controls bar: storage pills (scrollable) + Browse toggle
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(activity);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams hsvLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        final LinearLayout pillsRow = new LinearLayout(activity);
        pillsRow.setOrientation(LinearLayout.HORIZONTAL);
        pillsRow.setGravity(Gravity.CENTER_VERTICAL);
        hsv.addView(pillsRow);
        topBar.addView(hsv, hsvLp);

        final TextView btnMode = new TextView(activity);
        btnMode.setText("Browse");
        btnMode.setTextSize(11.5f);
        btnMode.setTypeface(null, android.graphics.Typeface.BOLD);
        btnMode.setTextColor(Color.parseColor("#C5CAD3"));
        btnMode.setBackgroundResource(R.drawable.bg_btn_outline);
        btnMode.setPadding((int) (10 * d), (int) (5 * d), (int) (10 * d), (int) (5 * d));
        btnMode.setClickable(true);
        btnMode.setFocusable(true);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modeLp.leftMargin = (int) (8 * d);
        topBar.addView(btnMode, modeLp);

        container.addView(topBar);

        final TextView tvStatus = new TextView(activity);
        tvStatus.setTextColor(Color.parseColor("#8A909E"));
        tvStatus.setTextSize(11f);
        tvStatus.setSingleLine(true);
        tvStatus.setEllipsize(TextUtils.TruncateAt.START);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = (int) (8 * d);
        container.addView(tvStatus, statusLp);

        final android.widget.Button btnGrant = new android.widget.Button(activity);
        btnGrant.setText("Grant Storage Access");
        btnGrant.setAllCaps(false);
        btnGrant.setTextSize(12.5f);
        btnGrant.setTypeface(null, android.graphics.Typeface.BOLD);
        btnGrant.setTextColor(Color.parseColor("#090A0C"));
        btnGrant.setBackgroundResource(R.drawable.bg_btn_primary);
        if (Build.VERSION.SDK_INT >= 21) btnGrant.setStateListAnimator(null);
        btnGrant.setPadding((int) (14 * d), (int) (7 * d), (int) (14 * d), (int) (7 * d));
        btnGrant.setMinimumHeight(0);
        btnGrant.setVisibility(View.GONE);
        LinearLayout.LayoutParams grantLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (36 * d));
        grantLp.topMargin = (int) (8 * d);
        container.addView(btnGrant, grantLp);
        btnGrant.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestStoragePermission(activity);
            }
        });

        final ListView lv = new ListView(activity);
        lv.setDivider(new ColorDrawable(Color.parseColor("#1E2128")));
        lv.setDividerHeight(Math.max(1, (int) d));
        final LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (180 * d));
        llp.topMargin = (int) (6 * d);
        container.addView(lv, llp);

        final List<Entry> entries = new ArrayList<>();
        final PackageManager pm = activity.getPackageManager();
        final List<TextView> pillViews = new ArrayList<>();

        final BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return entries.size();
            }

            @Override
            public Object getItem(int position) {
                return entries.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                ImageView iv;
                TextView tvName;
                TextView tvSub;
                TextView tvBadge;
                if (convertView instanceof LinearLayout) {
                    row = (LinearLayout) convertView;
                    iv = (ImageView) row.getChildAt(0);
                    LinearLayout col = (LinearLayout) row.getChildAt(1);
                    tvName = (TextView) col.getChildAt(0);
                    tvSub = (TextView) col.getChildAt(1);
                    tvBadge = (TextView) row.getChildAt(2);
                } else {
                    row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding((int) (4 * d), (int) (9 * d), (int) (4 * d), (int) (9 * d));

                    iv = new ImageView(activity);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    row.addView(iv, new LinearLayout.LayoutParams((int) (38 * d), (int) (38 * d)));

                    LinearLayout col = new LinearLayout(activity);
                    col.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    clp.leftMargin = (int) (11 * d);

                    tvName = new TextView(activity);
                    tvName.setTextSize(13.5f);
                    tvName.setSingleLine(true);
                    tvName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    col.addView(tvName);

                    tvSub = new TextView(activity);
                    tvSub.setTextColor(Color.parseColor("#8A909E"));
                    tvSub.setTextSize(11f);
                    tvSub.setSingleLine(true);
                    tvSub.setEllipsize(TextUtils.TruncateAt.START);
                    col.addView(tvSub);

                    row.addView(col, clp);

                    tvBadge = new TextView(activity);
                    tvBadge.setTextSize(10f);
                    tvBadge.setTypeface(null, android.graphics.Typeface.BOLD);
                    tvBadge.setPadding((int) (7 * d), (int) (2 * d), (int) (7 * d), (int) (2 * d));
                    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    blp.leftMargin = (int) (8 * d);
                    row.addView(tvBadge, blp);
                }

                final Entry e = entries.get(position);
                if (e.isParent) {
                    iv.setImageResource(R.drawable.ic_back);
                    iv.setColorFilter(Color.parseColor("#8A909E"));
                    tvName.setText("..  (Up)");
                    tvName.setTextColor(Color.parseColor("#8A909E"));
                    tvSub.setText("Parent folder");
                    tvSub.setVisibility(View.VISIBLE);
                    tvBadge.setVisibility(View.GONE);
                } else if (e.isDir) {
                    iv.setImageResource(R.drawable.ic_folder);
                    iv.clearColorFilter();
                    tvName.setText(e.name);
                    tvName.setTextColor(Color.parseColor("#38BDF8"));
                    tvSub.setText("Folder");
                    tvSub.setVisibility(View.VISIBLE);
                    tvBadge.setText("DIR");
                    tvBadge.setTextColor(Color.parseColor("#38BDF8"));
                    tvBadge.setBackgroundResource(R.drawable.bg_pill_std);
                    tvBadge.setVisibility(View.VISIBLE);
                } else {
                    iv.clearColorFilter();
                    Drawable icon = e.cachedIcon != null ? e.cachedIcon : ICON_CACHE.get(e.path);
                    String label = e.resolvedLabel != null ? e.resolvedLabel : LABEL_CACHE.get(e.path);
                    if (icon != null) {
                        iv.setImageDrawable(icon);
                    } else {
                        boolean isApk = e.name.toLowerCase(Locale.US).endsWith(".apk");
                        iv.setImageResource(isApk ? R.drawable.ic_tool_clone : R.drawable.ic_tool_xapk);
                    }
                    tvName.setText(label != null && !label.isEmpty() ? label : e.name);
                    tvName.setTextColor(Color.parseColor("#F3F4F6"));
                    tvSub.setText(e.subtitle);
                    tvSub.setVisibility(e.subtitle != null && !e.subtitle.isEmpty() ? View.VISIBLE : View.GONE);

                    if (e.badge != null && !e.badge.isEmpty()) {
                        tvBadge.setText(e.badge);
                        boolean isApk = "APK".equals(e.badge);
                        tvBadge.setTextColor(Color.parseColor(isApk ? "#30D158" : "#22D3EE"));
                        tvBadge.setBackgroundResource(isApk ? R.drawable.bg_pill_applied : R.drawable.bg_pill_std);
                        tvBadge.setVisibility(View.VISIBLE);
                    } else {
                        tvBadge.setVisibility(View.GONE);
                    }

                    if (!e.iconAttempted && icon == null) {
                        e.iconAttempted = true;
                        final String targetPath = e.path;
                        final String targetName = e.name;
                        ICON_EXEC.execute(new Runnable() {
                            @Override
                            public void run() {
                                loadPackageIconAndLabel(activity, pm, targetPath, targetName);
                                MAIN.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        e.cachedIcon = ICON_CACHE.get(targetPath);
                                        e.resolvedLabel = LABEL_CACHE.get(targetPath);
                                        notifyDataSetChanged();
                                    }
                                });
                            }
                        });
                    }
                }
                return row;
            }
        };
        lv.setAdapter(adapter);

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setView(container)
                .setNegativeButton("Cancel", null)
                .create();

        final Runnable refreshPills = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < pillViews.size(); i++) {
                    TextView pill = pillViews.get(i);
                    boolean active = (i == activeRootIdx[0]);
                    pill.setTextColor(Color.parseColor(active ? "#30D158" : "#8A909E"));
                    pill.setBackgroundResource(active ? R.drawable.bg_pill_applied : R.drawable.bg_pill_std);
                }
                btnMode.setText(browseMode[0] ? "Packages" : "Browse");
            }
        };

        final Runnable loadContent = new Runnable() {
            @Override
            public void run() {
                if (roots.isEmpty()) {
                    tvStatus.setText("Detecting storage...");
                    return;
                }
                final int mySeq = ++loadSeq[0];
                final StorageRoot root = roots.get(activeRootIdx[0]);
                final boolean browsing = browseMode[0];
                final String dirPath = currentDir[0];

                tvStatus.setText(browsing
                        ? (dirPath + "  (Loading...)")
                        : ("Scanning " + root.label + "..."));
                entries.clear();
                adapter.notifyDataSetChanged();

                SCAN_EXEC.execute(new Runnable() {
                    @Override
                    public void run() {
                        final boolean[] usedRoot = {false};
                        final List<Entry> loaded = browsing
                                ? listDirectory(activity, dirPath, allowedExtensions, usedRoot)
                                : scanPackagesInRoot(activity, root.path, allowedExtensions, usedRoot);

                        MAIN.post(new Runnable() {
                            @Override
                            public void run() {
                                if (mySeq != loadSeq[0] || activity.isFinishing() || !dialog.isShowing()) return;
                                entries.clear();
                                if (browsing) {
                                    tvStatus.setText(dirPath + (usedRoot[0] ? "  • Root" : ""));
                                    if (!normalizePath(dirPath).equals(normalizePath(root.path))
                                            && !dirPath.equals("/")) {
                                        File parent = new File(dirPath).getParentFile();
                                        if (parent != null) {
                                            entries.add(new Entry("..", parent.getAbsolutePath(),
                                                    "Parent folder", null, true, true));
                                        }
                                    }
                                    entries.addAll(loaded);
                                } else {
                                    String suffix = usedRoot[0] ? " • Root" : "";
                                    if (loaded.isEmpty()) {
                                        tvStatus.setText("No matching files in " + root.label + suffix);
                                    } else {
                                        tvStatus.setText(loaded.size() + " file" + (loaded.size() == 1 ? "" : "s")
                                                + " in " + root.label + suffix);
                                    }
                                    entries.addAll(loaded);
                                }
                                adapter.notifyDataSetChanged();
                                int count = entries.size();
                                int targetH = (int) (Math.min(360, Math.max(128, count * 64)) * d);
                                if (llp.height != targetH) {
                                    llp.height = targetH;
                                    lv.setLayoutParams(llp);
                                }

                                if (loaded.isEmpty() && !usedRoot[0]
                                        && !RootInstaller.checkRootIfAllowed(activity)
                                        && !hasStoragePermission(activity)) {
                                    tvStatus.setText("Storage permission required to scan files");
                                    btnGrant.setVisibility(View.VISIBLE);
                                    lv.setVisibility(View.GONE);
                                } else {
                                    btnGrant.setVisibility(View.GONE);
                                    lv.setVisibility(View.VISIBLE);
                                }
                            }
                        });
                    }
                });
            }
        };

        final Runnable populateRootPills = new Runnable() {
            @Override
            public void run() {
                pillsRow.removeAllViews();
                pillViews.clear();
                for (int i = 0; i < roots.size(); i++) {
                    final int idx = i;
                    StorageRoot r = roots.get(i);
                    TextView pill = new TextView(activity);
                    pill.setText(r.label);
                    pill.setTextSize(11.5f);
                    pill.setTypeface(null, android.graphics.Typeface.BOLD);
                    pill.setPadding((int) (10 * d), (int) (5 * d), (int) (10 * d), (int) (5 * d));
                    pill.setClickable(true);
                    pill.setFocusable(true);
                    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (i > 0) plp.leftMargin = (int) (6 * d);
                    pill.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            activeRootIdx[0] = idx;
                            currentDir[0] = roots.get(idx).path;
                            refreshPills.run();
                            loadContent.run();
                        }
                    });
                    pillsRow.addView(pill, plp);
                    pillViews.add(pill);
                }
                refreshPills.run();
            }
        };

        btnMode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (roots.isEmpty()) return;
                browseMode[0] = !browseMode[0];
                currentDir[0] = roots.get(activeRootIdx[0]).path;
                refreshPills.run();
                loadContent.run();
            }
        });

        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= entries.size()) return;
                final Entry e = entries.get(position);
                if (e.isDir) {
                    currentDir[0] = e.path;
                    loadContent.run();
                    return;
                }
                tvStatus.setText("Opening " + e.name + "...");
                lv.setEnabled(false);
                SCAN_EXEC.execute(new Runnable() {
                    @Override
                    public void run() {
                        File direct = new File(e.path);
                        final File resultFile;
                        final boolean isTemp;
                        if (direct.canRead() && direct.length() > 0) {
                            resultFile = direct;
                            isTemp = false;
                        } else if (RootInstaller.checkRootIfAllowed(activity)) {
                            File staged = stageViaRoot(activity, e.path, e.name);
                            resultFile = staged;
                            isTemp = (staged != null);
                        } else {
                            resultFile = null;
                            isTemp = false;
                        }
                        MAIN.post(new Runnable() {
                            @Override
                            public void run() {
                                if (activity.isFinishing()) return;
                                if (resultFile == null) {
                                    lv.setEnabled(true);
                                    tvStatus.setText("Cannot read " + e.name);
                                    if (!hasStoragePermission(activity)) {
                                        requestStoragePermission(activity);
                                    }
                                    Toast.makeText(activity, "Cannot read selected file", Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                try {
                                    dialog.dismiss();
                                } catch (Exception ignored) {
                                }
                                if (listener != null) {
                                    listener.onFilePicked(resultFile, isTemp);
                                }
                            }
                        });
                    }
                });
            }
        });

        refreshPills.run();
        activeReloadCallback = new Runnable() {
            @Override
            public void run() {
                if (!activity.isFinishing() && dialog.isShowing()) {
                    loadContent.run();
                }
            }
        };
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                activeReloadCallback = null;
            }
        });
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                if (dialog.getWindow() != null) {
                    dialog.getWindow().setBackgroundDrawableResource(R.drawable.bg_dialog_dark);
                }
                tvStatus.setText("Detecting storage...");
                SCAN_EXEC.execute(new Runnable() {
                    @Override
                    public void run() {
                        final List<StorageRoot> detected = detectStorageRoots(activity);
                        MAIN.post(new Runnable() {
                            @Override
                            public void run() {
                                if (activity.isFinishing() || !dialog.isShowing()) return;
                                roots.clear();
                                roots.addAll(detected);
                                if (roots.isEmpty()) {
                                    tvStatus.setText("No storage volumes detected");
                                    return;
                                }
                                activeRootIdx[0] = 0;
                                currentDir[0] = roots.get(0).path;
                                populateRootPills.run();
                                loadContent.run();
                            }
                        });
                    }
                });
            }
        });
        dialog.show();
    }

    private static List<Entry> scanPackagesInRoot(Activity activity, String rootPath,
                                                  String[] allowedExts, boolean[] usedRootOut) {
        List<Entry> results = new ArrayList<>();
        String normRoot = normalizePath(rootPath);

        // Try direct File recursion first
        File rootDir = new File(normRoot);
        if (rootDir.isDirectory() && rootDir.canRead()) {
            scanRecursive(rootDir, normRoot, allowedExts, 0, 4, results);
        }

        // If empty or restricted, fall back to root shell find (sees Downloads & SD cards on API 30+)
        if (results.isEmpty() && RootInstaller.checkRootIfAllowed(activity)) {
            usedRootOut[0] = true;
            StringBuilder extExpr = new StringBuilder();
            for (int i = 0; i < allowedExts.length; i++) {
                if (i > 0) extExpr.append(" -o ");
                extExpr.append("-iname '*").append(allowedExts[i]).append("'");
            }
            String qRoot = shellQuote(normRoot);
            String cmd = "find " + qRoot
                    + " -maxdepth 4 \\( -path '*/Android/*' -o -path '*/.*' \\) -prune -o -type f \\( "
                    + extExpr + " \\) -print 2>/dev/null | head -n 120";
            RootInstaller.InstallResult res = RootInstaller.runShell(cmd);
            if (res.success && res.message != null && !res.message.trim().isEmpty()) {
                for (String raw : res.message.split("\\r?\\n")) {
                    String path = raw.trim();
                    if (path.isEmpty()) continue;
                    String name = new File(path).getName();
                    if (!matchesExtension(name, allowedExts)) continue;
                    long sz = querySizeViaRoot(path);
                    String rel = relativeDisplayPath(normRoot, path);
                    String sub = rel + (sz >= 0 ? (" • " + XapkInstaller.formatBytes(sz)) : "");
                    results.add(new Entry(name, path, sub, extBadge(name), false, false));
                }
            }
        }

        Collections.sort(results, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return results;
    }

    private static void scanRecursive(File dir, String rootPath, String[] allowedExts,
                                      int depth, int maxDepth, List<Entry> out) {
        if (depth > maxDepth || out.size() >= 120) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (out.size() >= 120) return;
            String name = f.getName();
            if (name == null || name.startsWith(".")) continue;
            if (f.isDirectory()) {
                if ("Android".equals(name)) continue;
                scanRecursive(f, rootPath, allowedExts, depth + 1, maxDepth, out);
            } else if (matchesExtension(name, allowedExts)) {
                long sz = f.length();
                String rel = relativeDisplayPath(rootPath, f.getAbsolutePath());
                String sub = rel + (sz >= 0 ? (" • " + XapkInstaller.formatBytes(sz)) : "");
                out.add(new Entry(name, f.getAbsolutePath(), sub, extBadge(name), false, false));
            }
        }
    }

    private static List<Entry> listDirectory(Activity activity, String dirPath,
                                             String[] allowedExts, boolean[] usedRootOut) {
        List<Entry> result = new ArrayList<>();
        File dir = new File(dirPath);
        File[] children = null;
        try {
            if (dir.isDirectory() && dir.canRead()) {
                children = dir.listFiles();
            }
        } catch (Throwable ignored) {
        }

        if (children != null && children.length > 0) {
            for (File f : children) {
                String name = f.getName();
                if (name == null || name.startsWith(".")) continue;
                if (f.isDirectory()) {
                    result.add(new Entry(name, f.getAbsolutePath(), "Folder", "DIR", true, false));
                } else if (matchesExtension(name, allowedExts)) {
                    long sz = f.length();
                    String sub = sz >= 0 ? XapkInstaller.formatBytes(sz) : "";
                    result.add(new Entry(name, f.getAbsolutePath(), sub, extBadge(name), false, false));
                }
            }
            sortEntries(result);
            return result;
        }

        if (RootInstaller.checkRootIfAllowed(activity)) {
            usedRootOut[0] = true;
            String q = shellQuote(dirPath);
            RootInstaller.InstallResult res = RootInstaller.runShell("ls -1p " + q + " 2>/dev/null");
            if (res.success && res.message != null && !res.message.trim().isEmpty()) {
                for (String raw : res.message.split("\\r?\\n")) {
                    String name = raw.trim();
                    if (name.isEmpty() || name.startsWith(".")) continue;
                    boolean isDir = name.endsWith("/");
                    if (isDir) {
                        String clean = name.substring(0, name.length() - 1);
                        if (clean.isEmpty()) continue;
                        result.add(new Entry(clean, joinPath(dirPath, clean), "Folder", "DIR", true, false));
                    } else if (matchesExtension(name, allowedExts)) {
                        String full = joinPath(dirPath, name);
                        long sz = querySizeViaRoot(full);
                        String sub = sz >= 0 ? XapkInstaller.formatBytes(sz) : "";
                        result.add(new Entry(name, full, sub, extBadge(name), false, false));
                    }
                }
                sortEntries(result);
            }
        }
        return result;
    }

    private static void loadPackageIconAndLabel(Activity activity, PackageManager pm,
                                                String path, String displayName) {
        if (ICON_CACHE.containsKey(path)) return;
        Drawable icon = null;
        String label = null;
        File f = new File(path);
        File probeTemp = null;
        String low = displayName.toLowerCase(Locale.US);

        try {
            File target = f;
            boolean directReadable = false;
            try {
                directReadable = f.canRead() && f.length() > 0;
            } catch (Throwable ignored) {
            }

            if (!directReadable && RootInstaller.checkRootIfAllowed(activity)) {
                int uid = android.os.Process.myUid();
                String ownerPerm = " && chown " + uid + ":" + uid + " ";
                if (low.endsWith(".apk")) {
                    File tmp = new File(activity.getCacheDir(), "icon_probe_" + System.currentTimeMillis() + ".apk");
                    String qTmp = shellQuote(tmp.getAbsolutePath());
                    RootInstaller.InstallResult cpRes = RootInstaller.runShell(
                            "cp " + shellQuote(path) + " " + qTmp
                                    + ownerPerm + qTmp + " && chmod 600 " + qTmp);
                    if (cpRes.success && tmp.exists() && tmp.length() > 0) {
                        target = tmp;
                        probeTemp = tmp;
                    }
                } else {
                    // For XAPK/APKS/APKM, extract icon.png/webp directly without copying huge archives
                    File tmpIcon = new File(activity.getCacheDir(), "icon_probe_" + System.currentTimeMillis() + ".img");
                    String qTmpIcon = shellQuote(tmpIcon.getAbsolutePath());
                    String cmd = "(unzip -p " + shellQuote(path) + " icon.png 2>/dev/null"
                            + " || unzip -p " + shellQuote(path) + " icon.webp 2>/dev/null"
                            + " || unzip -p " + shellQuote(path) + " icon.jpg 2>/dev/null) > "
                            + qTmpIcon + ownerPerm + qTmpIcon + " && chmod 600 " + qTmpIcon;
                    RootInstaller.InstallResult uzRes = RootInstaller.runShell(cmd);
                    if (uzRes.success && tmpIcon.exists() && tmpIcon.length() > 0) {
                        Bitmap bmp = BitmapFactory.decodeFile(tmpIcon.getAbsolutePath());
                        if (bmp != null) {
                            int maxPx = (int) (56 * activity.getResources().getDisplayMetrics().density);
                            if (bmp.getWidth() > maxPx || bmp.getHeight() > maxPx) {
                                bmp = Bitmap.createScaledBitmap(bmp, maxPx, maxPx, true);
                            }
                            icon = new BitmapDrawable(activity.getResources(), bmp);
                        }
                    }
                    if (tmpIcon.exists()) tmpIcon.delete();
                }
            }

            if (icon == null && target.canRead() && target.length() > 0) {
                if (low.endsWith(".apk")) {
                    PackageInfo pi = pm.getPackageArchiveInfo(target.getAbsolutePath(), 0);
                    if (pi != null && pi.applicationInfo != null) {
                        ApplicationInfo ai = pi.applicationInfo;
                        ai.sourceDir = target.getAbsolutePath();
                        ai.publicSourceDir = target.getAbsolutePath();
                        try {
                            icon = ai.loadIcon(pm);
                        } catch (Throwable ignored) {
                        }
                        try {
                            CharSequence cs = ai.loadLabel(pm);
                            if (cs != null && cs.length() > 0) label = cs.toString();
                        } catch (Throwable ignored) {
                        }
                    }
                } else {
                    ZipFile zf = null;
                    try {
                        zf = new ZipFile(target);
                        ZipEntry iconEntry = zf.getEntry("icon.png");
                        if (iconEntry == null) iconEntry = zf.getEntry("icon.webp");
                        if (iconEntry == null) {
                            Enumeration<? extends ZipEntry> en = zf.entries();
                            while (en.hasMoreElements()) {
                                ZipEntry ze = en.nextElement();
                                String zn = ze.getName().toLowerCase(Locale.US);
                                if ((zn.equals("icon.jpg") || zn.endsWith("/icon.png") || zn.endsWith("/icon.webp"))
                                        && ze.getSize() > 0 && ze.getSize() < 1024 * 1024) {
                                    iconEntry = ze;
                                    break;
                                }
                            }
                        }
                        if (iconEntry != null) {
                            InputStream is = zf.getInputStream(iconEntry);
                            try {
                                Bitmap bmp = BitmapFactory.decodeStream(is);
                                if (bmp != null) {
                                    int maxPx = (int) (56 * activity.getResources().getDisplayMetrics().density);
                                    if (bmp.getWidth() > maxPx || bmp.getHeight() > maxPx) {
                                        bmp = Bitmap.createScaledBitmap(bmp, maxPx, maxPx, true);
                                    }
                                    icon = new BitmapDrawable(activity.getResources(), bmp);
                                }
                            } finally {
                                try {
                                    is.close();
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    } finally {
                        if (zf != null) {
                            try {
                                zf.close();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (probeTemp != null && probeTemp.exists()) {
                probeTemp.delete();
            }
        }

        if (icon != null) ICON_CACHE.put(path, icon);
        if (label != null) LABEL_CACHE.put(path, label);
    }

    private static String extBadge(String name) {
        if (name == null) return "";
        String low = name.toLowerCase(Locale.US);
        if (low.endsWith(".xapk")) return "XAPK";
        if (low.endsWith(".apks")) return "APKS";
        if (low.endsWith(".apkm")) return "APKM";
        if (low.endsWith(".apk")) return "APK";
        return "";
    }

    private static String relativeDisplayPath(String rootPath, String fullPath) {
        String normRoot = normalizePath(rootPath);
        String normFull = normalizePath(fullPath);
        if (normFull.startsWith(normRoot + "/")) {
            return normFull.substring(normRoot.length() + 1);
        }
        return new File(fullPath).getName();
    }

    private static String normalizePath(String p) {
        if (p == null) return "";
        String s = p.trim();
        while (s.length() > 1 && s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static long querySizeViaRoot(String path) {
        RootInstaller.InstallResult res = RootInstaller.runShell(
                "stat -c %s " + shellQuote(path) + " 2>/dev/null || wc -c < " + shellQuote(path) + " 2>/dev/null"
        );
        if (res.success && res.message != null) {
            try {
                return Long.parseLong(res.message.trim().split("\\s+")[0]);
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }

    private static File stageViaRoot(Activity activity, String srcPath, String displayName) {
        File cacheDir = activity.getCacheDir();
        File[] old = cacheDir.listFiles();
        if (old != null) {
            for (File f : old) {
                if (f.getName().startsWith("picked_")) {
                    f.delete();
                }
            }
        }
        String safeName = displayName.replaceAll("[^a-zA-Z0-9._-]", "_");
        File dst = new File(cacheDir, "picked_" + safeName);
        String qDst = shellQuote(dst.getAbsolutePath());
        int uid = android.os.Process.myUid();
        String cmd = "cp " + shellQuote(srcPath) + " " + qDst
                + " && chown " + uid + ":" + uid + " " + qDst
                + " && chmod 600 " + qDst;
        RootInstaller.InstallResult res = RootInstaller.runShell(cmd);
        if (res.success && dst.exists() && dst.length() > 0) {
            return dst;
        }
        return null;
    }

    private static boolean matchesExtension(String name, String[] allowedExts) {
        if (allowedExts == null || allowedExts.length == 0) return true;
        String low = name.toLowerCase(Locale.US);
        for (String ext : allowedExts) {
            if (low.endsWith(ext.toLowerCase(Locale.US))) return true;
        }
        return false;
    }

    private static void sortEntries(List<Entry> list) {
        Collections.sort(list, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
                return a.name.compareToIgnoreCase(b.name);
            }
        });
    }

    private static String joinPath(String dir, String name) {
        return dir.endsWith("/") ? (dir + name) : (dir + "/" + name);
    }

    private static String shellQuote(String s) {
        return RootInstaller.shellQuote(s);
    }
}
