package com.cikuya.toolbox;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class AppsTab {
    private static final int FILTER_ALL = 0;
    private static final int FILTER_ENABLED = 1;
    private static final int FILTER_DISABLED = 2;
    private static final int FILTER_USER = 3;
    private static final int FILTER_SYSTEM = 4;

    private final Activity activity;
    private final View root;
    private final Runnable onAppsChanged;

    private PackageManager getPackageManager() { return activity.getPackageManager(); }
    private String getPackageName() { return activity.getPackageName(); }
    private android.content.res.Resources getResources() { return activity.getResources(); }
    private Object getSystemService(String name) { return activity.getSystemService(name); }
    private void startActivity(Intent intent) { activity.startActivity(intent); }

    private static final Set<String> PROTECTED_PACKAGES = new HashSet<>(Arrays.asList(
            // Toolbox suite
            "com.cikuya.toolbox",
            "com.cikuya.launcher",
            "com.cikuya.keyboard",
            // Core Android 10+ OS framework & UI
            "android",
            "com.android.systemui",
            "com.android.settings",
            "com.android.providers.settings",
            "com.android.shell",
            "com.android.keychain",
            "com.android.inputdevices",
            "com.android.location.fused",
            "com.android.proxyhandler",
            "com.android.vpndialogs",
            "com.android.phone",
            "com.android.server.telecom",
            "com.android.providers.telephony",
            // Package installer, permissions & Mainline core (Android 10+)
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.modulemetadata",
            "com.google.android.modulemetadata",
            "android.ext.services",
            "com.google.android.ext.services",
            "android.ext.shared",
            "com.google.android.ext.shared",
            // Storage, downloads & WebView (Android 10+ scoped storage)
            "com.android.externalstorage",
            "com.android.providers.downloads",
            "com.android.providers.media",
            "com.android.providers.media.module",
            "com.google.android.providers.media.module",
            "com.android.documentsui",
            "com.google.android.documentsui",
            "com.android.webview",
            "com.google.android.webview",
            // Network stack & connectivity (Android 10+ Mainline)
            "com.android.networkstack",
            "com.google.android.networkstack",
            "com.android.networkstack.inprocess",
            "com.android.networkstack.permissionconfig",
            "com.google.android.networkstack.permissionconfig",
            "com.android.networkstack.tethering",
            "com.google.android.networkstack.tethering",
            "com.android.connectivity.resources",
            "com.google.android.connectivity.resources",
            "com.android.wifi.resources",
            "com.google.android.wifi.resources"
    ));

    private static final String GBOARD_PKG = "com.google.android.inputmethod.latin";
    private static final String KBOARD_PKG = "com.cikuya.keyboard";
    private static final String KBOARD_IME = "com.cikuya.keyboard/.KBoard";

    // Tested safe baseline bloatware list (Standard preset: 46 apps)
    private static final String[] DEBLOAT_STANDARD = {
            "com.og.launcher",
            "com.og.toolcenter",
            "com.og.gamecenter",
            "com.mmbox.xbrowser",
            "com.android.toolkit",
            "com.android.tools",
            "com.android12.launcher3",
            "com.android.market",
            "net.sourceforge.opencamera",
            "com.android.camera2",
            "com.android.email",
            "com.android.messaging",
            "com.android.dialer",
            "com.android.gallery3d",
            "com.android.calendar",
            "com.android.quicksearchbox",
            "com.android.chrome",
            "com.android.browser",
            "com.android.vending",
            "com.android.contacts",
            "com.google.android.contacts",
            "com.android.deskclock",
            "com.android.music",
            "com.google.android.play.games",
            "com.android.printspooler",
            "com.android.bips",
            "com.android.printservice.recommendation",
            "com.android.nfc",
            "com.android.bluetooth",
            "com.android.simappdialog",
            "com.android.cameraextensions",
            "com.android.dreams.basic",
            "com.android.dreams.phototable",
            "com.android.egg",
            "com.android.bookmarkprovider",
            "com.android.traceur",
            "com.android.musicfx",
            "com.android.wallpaper.livepicker",
            "com.android.soundpicker",
            "com.android.htmlviewer",
            "com.android.providers.downloads.ui",
            "com.android.providers.calendar",
            "com.android.providers.contacts",
            "com.android.providers.blockednumber",
            "com.android.providers.userdictionary",
            "com.google.android.tts"
    };

    // Additional minor AOSP / emulator launcher packages included in Full preset (22 apps)
    private static final String[] DEBLOAT_FULL_EXTRA = {
            "app.lawnchair",
            "com.android.launcher3",
            "com.android.wallpaperpicker",
            "com.android.wallpapercropper",
            "com.android.wallpaperbackup",
            "com.android.backupconfirm",
            "com.android.sharedstoragebackup",
            "com.android.localtransport",
            "com.android.managedprovisioning",
            "com.android.companiondevicemanager",
            "com.android.smspush",
            "com.android.settings.intelligence",
            "com.android.onetimeinitializer",
            "com.android.hotspot2.osulogin",
            "com.android.cts.ctsshim",
            "com.android.cts.priv.ctsshim",
            "com.android.internal.display.cutout.emulation.corner",
            "com.android.internal.display.cutout.emulation.double",
            "com.android.internal.display.cutout.emulation.hole",
            "com.android.internal.display.cutout.emulation.tall",
            "com.android.internal.display.cutout.emulation.waterfall",
            "com.android.theme.font.notoserifsource"
    };

    private static class Item {
        final String packageName;
        final String label;
        final boolean isSystem;
        final boolean isProtected;
        final boolean isGame;
        final boolean launchable;
        boolean enabled;
        boolean busy;
        Drawable icon;

        Item(String packageName, String label, boolean isSystem, boolean isProtected,
             boolean isGame, boolean launchable, boolean enabled) {
            this.packageName = packageName;
            this.label = label;
            this.isSystem = isSystem;
            this.isProtected = isProtected;
            this.isGame = isGame;
            this.launchable = launchable;
            this.enabled = enabled;
        }
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService iconExecutor = Executors.newFixedThreadPool(2);

    private final List<Item> allItems = new ArrayList<>();
    private final List<Item> filteredItems = new ArrayList<>();
    private final Map<String, Drawable> iconCache = new HashMap<>();
    private final List<Button> filterButtons = new ArrayList<>();

    private TextView tvSubtitle;
    private EditText etSearch;
    private Button btnPreset;
    private LinearLayout filterContainer;
    private LinearLayout restoreBar;
    private TextView tvRestoreLabel;
    private Button btnEnableToolbox;
    private final Set<String> savedFloatingPkgs = new HashSet<>();
    private ListView lvApps;
    private AppAdapter adapter;

    private int activeFilter = FILTER_USER;
    private String searchQuery = "";
    private volatile boolean rootAvailable = false;
    private volatile boolean batchBusy = false;
    private boolean pendingRefreshAfterUninstall = false;

    AppsTab(Activity activity, View root, Runnable onAppsChanged) {
        this.activity = activity;
        this.root = root;
        this.onAppsChanged = onAppsChanged;

        tvSubtitle = root.findViewById(R.id.tv_apps_subtitle);
        etSearch = root.findViewById(R.id.et_search);
        btnPreset = root.findViewById(R.id.btn_preset);
        filterContainer = root.findViewById(R.id.filter_container);
        restoreBar = root.findViewById(R.id.restore_bar);
        tvRestoreLabel = root.findViewById(R.id.tv_restore_label);
        btnEnableToolbox = root.findViewById(R.id.btn_enable_toolbox);
        lvApps = root.findViewById(R.id.lv_apps);
        savedFloatingPkgs.clear();
        savedFloatingPkgs.addAll(FreeformHelper.getSavedFloatingPackages(activity));

        btnEnableToolbox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!batchBusy) {
                    showEnableToolboxDialog();
                }
            }
        });

        btnPreset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!batchBusy) {
                    showDebloatPresetDialog();
                }
            }
        });

        setupFilterChips();

        adapter = new AppAdapter();
        lvApps.setAdapter(adapter);

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s.toString().trim().toLowerCase(Locale.US);
                applyFilter();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        loadApps();
    }

    void refresh() {
        savedFloatingPkgs.clear();
        savedFloatingPkgs.addAll(FreeformHelper.getSavedFloatingPackages(activity));
        loadApps();
    }

    void openDebloat() {
        if (!batchBusy) {
            showDebloatPresetDialog();
        }
    }

    void onResume() {
        if (pendingRefreshAfterUninstall) {
            pendingRefreshAfterUninstall = false;
            loadApps();
        }
    }

    void destroy() {
        executor.shutdownNow();
        iconExecutor.shutdownNow();
    }

    private void setupFilterChips() {
        String[] names = {"All", "Enabled", "Disabled", "User", "System"};
        filterContainer.removeAllViews();
        filterButtons.clear();
        float density = getResources().getDisplayMetrics().density;
        for (int i = 0; i < names.length; i++) {
            final int filterId = i;
            Button btn = new Button(activity);
            btn.setText(names[i]);
            btn.setAllCaps(false);
            btn.setTextSize(12f);
            btn.setMinHeight(0);
            btn.setMinWidth(0);
            btn.setStateListAnimator(null);
            int padH = (int) (13 * density);
            btn.setPadding(padH, 0, padH, 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, (int) (32 * density));
            if (i > 0) {
                lp.leftMargin = (int) (7 * density);
            }
            btn.setLayoutParams(lp);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    activeFilter = filterId;
                    updateFilterChipStyles();
                    applyFilter();
                }
            });
            filterButtons.add(btn);
            filterContainer.addView(btn);
        }
        updateFilterChipStyles();
    }

    private void updateFilterChipStyles() {
        for (int i = 0; i < filterButtons.size(); i++) {
            Button btn = filterButtons.get(i);
            if (i == activeFilter) {
                btn.setBackgroundResource(R.drawable.bg_pill_root);
                btn.setTextColor(Color.parseColor("#2ECC71"));
            } else {
                btn.setBackgroundResource(R.drawable.bg_pill_std);
                btn.setTextColor(Color.parseColor("#8A909E"));
            }
        }
    }

    private void loadApps() {
        tvSubtitle.setText("Loading apps...");
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean hasRoot = RootInstaller.checkRootIfAllowed(activity);
                rootAvailable = hasRoot;

                PackageManager pm = getPackageManager();
                int flags = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
                        ? PackageManager.MATCH_DISABLED_COMPONENTS
                        : PackageManager.GET_DISABLED_COMPONENTS;
                List<ApplicationInfo> installed = pm.getInstalledApplications(flags);
                final List<Item> loaded = new ArrayList<>(installed.size());
                for (ApplicationInfo ai : installed) {
                    if (ai == null || ai.packageName == null) continue;
                    String label;
                    try {
                        CharSequence cs = pm.getApplicationLabel(ai);
                        label = (cs != null && cs.length() > 0) ? cs.toString() : ai.packageName;
                    } catch (Exception e) {
                        label = ai.packageName;
                    }
                    boolean isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    boolean isProtected = PROTECTED_PACKAGES.contains(ai.packageName);
                    boolean isGame = (Build.VERSION.SDK_INT >= 26 && ai.category == ApplicationInfo.CATEGORY_GAME)
                            || (ai.flags & ApplicationInfo.FLAG_IS_GAME) != 0;
                    boolean launchable = ai.enabled && pm.getLaunchIntentForPackage(ai.packageName) != null;
                    loaded.add(new Item(ai.packageName, label, isSystem, isProtected, isGame, launchable, ai.enabled));
                }

                Collections.sort(loaded, new Comparator<Item>() {
                    @Override
                    public int compare(Item a, Item b) {
                        int c = a.label.compareToIgnoreCase(b.label);
                        return (c != 0) ? c : a.packageName.compareToIgnoreCase(b.packageName);
                    }
                });

                final Set<String> currentlyDisabled = new HashSet<>();
                for (Item it : loaded) {
                    if (!it.enabled && !it.isProtected) {
                        currentlyDisabled.add(it.packageName);
                    }
                }
                RootInstaller.retainDisabledByToolbox(activity, currentlyDisabled);

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        allItems.clear();
                        allItems.addAll(loaded);
                        applyFilter();
                    }
                });
            }
        });
    }

    private void applyFilter() {
        filteredItems.clear();
        int disabledCount = 0;
        for (Item item : allItems) {
            if (!item.enabled) disabledCount++;
            boolean matchFilter;
            switch (activeFilter) {
                case FILTER_ENABLED:      matchFilter = item.enabled; break;
                case FILTER_DISABLED:     matchFilter = !item.enabled; break;
                case FILTER_USER:         matchFilter = !item.isSystem; break;
                case FILTER_SYSTEM:       matchFilter = item.isSystem; break;
                default:                  matchFilter = true; break;
            }
            if (!matchFilter) continue;
            if (!searchQuery.isEmpty()) {
                boolean matchText = item.label.toLowerCase(Locale.US).contains(searchQuery)
                        || item.packageName.toLowerCase(Locale.US).contains(searchQuery);
                if (!matchText) continue;
            }
            filteredItems.add(item);
        }

        String mode = rootAvailable ? "Root" : "No Root";
        tvSubtitle.setText(allItems.size() + " apps • " + disabledCount + " disabled • " + mode);
        updateRestoreBar();
        adapter.notifyDataSetChanged();
    }

    private void launchSingleFloating(final Item item, final int slot) {
        if (slot == FreeformHelper.SLOT_FULLSCREEN) {
            savedFloatingPkgs.remove(item.packageName);
            FreeformHelper.setPackageFloatingSaved(activity, item.packageName, false);
        } else {
            savedFloatingPkgs.add(item.packageName);
            FreeformHelper.setPackageFloatingSaved(activity, item.packageName, true);
        }
        adapter.notifyDataSetChanged();
        if (slot != FreeformHelper.SLOT_FULLSCREEN) {
            activity.moveTaskToBack(true);
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean useRoot = rootAvailable || RootInstaller.checkRootIfAllowed(activity);
                rootAvailable = useRoot;
                FreeformHelper.syncSavedFloatingToGlobal(activity, useRoot);
                final FreeformHelper.Result res = FreeformHelper.launch(
                        activity, item.packageName, slot, useRoot);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!res.success) {
                            toast("Failed: " + res.message);
                        }
                    }
                });
            }
        });
    }

    private List<Item> getToolboxDisabledItems() {
        Set<String> tracked = RootInstaller.getDisabledByToolbox(activity);
        List<Item> result = new ArrayList<>();
        if (tracked.isEmpty()) {
            return result;
        }
        for (Item item : allItems) {
            if (!item.enabled && !item.isProtected && tracked.contains(item.packageName)) {
                result.add(item);
            }
        }
        return result;
    }

    private void updateRestoreBar() {
        if (restoreBar == null) return;
        if (activeFilter != FILTER_DISABLED) {
            restoreBar.setVisibility(View.GONE);
            return;
        }
        List<Item> items = getToolboxDisabledItems();
        if (items.isEmpty()) {
            restoreBar.setVisibility(View.GONE);
            return;
        }
        int count = items.size();
        tvRestoreLabel.setText(count + (count == 1 ? " app" : " apps") + " disabled by Toolbox");
        btnEnableToolbox.setText("Enable All (" + count + ")");
        btnEnableToolbox.setEnabled(!batchBusy);
        btnEnableToolbox.setAlpha(batchBusy ? 0.55f : 1f);
        restoreBar.setVisibility(View.VISIBLE);
    }

    private boolean isPackageInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void switchToKBoardIfGboard(String pkg) {
        if (GBOARD_PKG.equals(pkg) && isPackageInstalled(KBOARD_PKG)) {
            RootInstaller.runShell("ime enable " + KBOARD_IME + "; ime set " + KBOARD_IME);
        }
    }

    private RootInstaller.InstallResult forceDisablePackage(String pkg) {
        switchToKBoardIfGboard(pkg);
        String safePkg = pkg.replace("'", "'\\''");
        RootInstaller.InstallResult res = RootInstaller.runShell("pm disable-user --user 0 '" + safePkg + "'");
        if (!res.success) {
            res = RootInstaller.runShell("pm disable '" + safePkg + "'");
        }
        if (res.success) {
            RootInstaller.markDisabledByToolbox(activity, pkg);
            RootInstaller.runShell("am force-stop '" + safePkg + "'");
        }
        return res;
    }

    private RootInstaller.InstallResult enablePackage(String pkg) {
        String safePkg = pkg.replace("'", "'\\''");
        RootInstaller.InstallResult res = RootInstaller.runShell("pm enable '" + safePkg + "'");
        if (!res.success) {
            res = RootInstaller.runShell("pm enable --user 0 '" + safePkg + "'");
        }
        if (res.success) {
            RootInstaller.unmarkDisabledByToolbox(activity, pkg);
        }
        return res;
    }

    private void toggleApp(final Item item, final boolean targetEnabled) {
        if (item.isProtected || item.busy || batchBusy) {
            adapter.notifyDataSetChanged();
            return;
        }
        item.busy = true;
        adapter.notifyDataSetChanged();

        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean hasRoot = rootAvailable || RootInstaller.checkRootIfAllowed(activity);
                rootAvailable = hasRoot;
                final RootInstaller.InstallResult res = hasRoot
                        ? (targetEnabled ? enablePackage(item.packageName) : forceDisablePackage(item.packageName))
                        : new RootInstaller.InstallResult(false, "Root required");

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        item.busy = false;
                        if (res.success) {
                            item.enabled = targetEnabled;
                            applyFilter();
                            toast((targetEnabled ? "Enabled " : "Disabled ") + item.label);
                            notifyAppsChanged();
                        } else {
                            applyFilter();
                            toast(hasRoot ? ("Failed (" + res.message + ")") : "Root required");
                        }
                    }
                });
            }
        });
    }

    private void confirmUninstall(final Item item) {
        if (item.isProtected || item.busy || batchBusy) {
            return;
        }
        String msg = item.isSystem
                ? (item.packageName + "\n\nThis is a system app. With root, it will be uninstalled for the current user (user 0).")
                : (item.packageName + "\n\nRemove this app and its data?");
        new AlertDialog.Builder(activity)
                .setTitle("Uninstall " + item.label + "?")
                .setMessage(msg)
                .setPositiveButton("Uninstall", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        uninstallApp(item);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void uninstallApp(final Item item) {
        if (item.isProtected || item.busy || batchBusy) {
            return;
        }
        item.busy = true;
        adapter.notifyDataSetChanged();

        final String cmd = item.isSystem
                ? ("pm uninstall --user 0 " + RootInstaller.shellQuote(item.packageName))
                : ("pm uninstall " + RootInstaller.shellQuote(item.packageName));

        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean hasRoot = rootAvailable || RootInstaller.checkRootIfAllowed(activity);
                rootAvailable = hasRoot;

                if (!hasRoot) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            item.busy = false;
                            adapter.notifyDataSetChanged();
                            if (!item.isSystem) {
                                try {
                                    pendingRefreshAfterUninstall = true;
                                    Intent intent = new Intent(Intent.ACTION_DELETE);
                                    intent.setData(Uri.parse("package:" + item.packageName));
                                    startActivity(intent);
                                } catch (Exception e) {
                                    pendingRefreshAfterUninstall = false;
                                    toast("Cannot open uninstaller");
                                }
                            } else {
                                toast("Root required");
                            }
                        }
                    });
                    return;
                }

                final RootInstaller.InstallResult res = RootInstaller.runShell(cmd);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        item.busy = false;
                        if (res.success) {
                            allItems.remove(item);
                            iconCache.remove(item.packageName);
                            applyFilter();
                            toast("Uninstalled " + item.label);
                            notifyAppsChanged();
                        } else {
                            applyFilter();
                            toast("Failed (" + res.message + ")");
                        }
                    }
                });
            }
        });
    }

    private void showDebloatPresetDialog() {
        Map<String, Item> byPkg = new HashMap<>();
        for (Item item : allItems) {
            byPkg.put(item.packageName, item);
        }

        final List<Item> candidates = new ArrayList<>();
        final List<Boolean> isStandard = new ArrayList<>();
        int stdCount = 0;

        for (String pkg : DEBLOAT_STANDARD) {
            Item it = byPkg.get(pkg);
            if (it != null && it.enabled && !it.isProtected) {
                candidates.add(it);
                isStandard.add(true);
                stdCount++;
            }
        }
        for (String pkg : DEBLOAT_FULL_EXTRA) {
            Item it = byPkg.get(pkg);
            if (it != null && it.enabled && !it.isProtected) {
                candidates.add(it);
                isStandard.add(false);
            }
        }

        if (candidates.isEmpty()) {
            toast("Preset apps are already disabled or not installed");
            return;
        }

        final boolean[] checked = new boolean[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            checked[i] = isStandard.get(i);
        }

        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_debloat, null);
        final TextView tvSub = view.findViewById(R.id.tv_debloat_subtitle);
        final Button btnStandard = view.findViewById(R.id.btn_debloat_standard);
        final Button btnFull = view.findViewById(R.id.btn_debloat_full);
        final ListView lvItems = view.findViewById(R.id.lv_debloat_items);
        final Button btnCancel = view.findViewById(R.id.btn_debloat_cancel);
        final Button btnApply = view.findViewById(R.id.btn_debloat_apply);

        btnStandard.setText("Standard (" + stdCount + ")");
        btnFull.setText("Full (" + candidates.size() + ")");

        final boolean[] fullMode = {false};
        final Runnable updateUi = new Runnable() {
            @Override
            public void run() {
                int sel = 0;
                for (boolean b : checked) if (b) sel++;
                tvSub.setText(sel + " selected of " + candidates.size() + " available apps");
                btnApply.setText(sel > 0 ? ("Disable (" + sel + ")") : "Disable");
                btnApply.setEnabled(sel > 0);
                btnApply.setAlpha(sel > 0 ? 1f : 0.5f);

                btnStandard.setBackgroundResource(fullMode[0] ? R.drawable.bg_btn_secondary : R.drawable.bg_btn_primary);
                btnStandard.setTextColor(fullMode[0] ? Color.parseColor("#8A909E") : Color.parseColor("#090A0C"));
                btnFull.setBackgroundResource(fullMode[0] ? R.drawable.bg_btn_primary : R.drawable.bg_btn_secondary);
                btnFull.setTextColor(fullMode[0] ? Color.parseColor("#090A0C") : Color.parseColor("#8A909E"));
            }
        };

        final BaseAdapter listAdapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return candidates.size();
            }

            @Override
            public Object getItem(int position) {
                return candidates.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(final int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                android.widget.CheckBox cb;
                TextView tvName;
                TextView tvPkg;
                float d = getResources().getDisplayMetrics().density;
                if (convertView == null) {
                    row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                    int pv = (int) (8 * d);
                    int ph = (int) (6 * d);
                    row.setPadding(ph, pv, ph, pv);

                    cb = new android.widget.CheckBox(activity);
                    cb.setFocusable(false);
                    cb.setClickable(false);
                    if (android.os.Build.VERSION.SDK_INT >= 21) {
                        cb.setButtonTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#2ECC71")));
                    }
                    row.addView(cb);

                    LinearLayout texts = new LinearLayout(activity);
                    texts.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    tlp.leftMargin = (int) (6 * d);

                    tvName = new TextView(activity);
                    tvName.setTextColor(Color.parseColor("#F5F6F8"));
                    tvName.setTextSize(13f);
                    tvName.setSingleLine(true);
                    tvName.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    texts.addView(tvName);

                    tvPkg = new TextView(activity);
                    tvPkg.setTextColor(Color.parseColor("#8A909E"));
                    tvPkg.setTextSize(11f);
                    tvPkg.setSingleLine(true);
                    tvPkg.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    texts.addView(tvPkg);

                    row.addView(texts, tlp);
                    row.setTag(new Object[]{cb, tvName, tvPkg});
                } else {
                    row = (LinearLayout) convertView;
                    Object[] tag = (Object[]) row.getTag();
                    cb = (android.widget.CheckBox) tag[0];
                    tvName = (TextView) tag[1];
                    tvPkg = (TextView) tag[2];
                }
                Item it = candidates.get(position);
                cb.setChecked(checked[position]);
                tvName.setText(it.label);
                tvPkg.setText(it.packageName + (isStandard.get(position) ? "" : " • Extra"));
                return row;
            }
        };

        lvItems.setAdapter(listAdapter);
        lvItems.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View v, int position, long id) {
                checked[position] = !checked[position];
                listAdapter.notifyDataSetChanged();
                updateUi.run();
            }
        });

        btnStandard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fullMode[0] = false;
                for (int i = 0; i < candidates.size(); i++) {
                    checked[i] = isStandard.get(i);
                }
                listAdapter.notifyDataSetChanged();
                updateUi.run();
            }
        });

        btnFull.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fullMode[0] = true;
                for (int i = 0; i < candidates.size(); i++) {
                    checked[i] = true;
                }
                listAdapter.notifyDataSetChanged();
                updateUi.run();
            }
        });

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(view)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        }

        btnCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });

        btnApply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                List<Item> selected = new ArrayList<>();
                for (int i = 0; i < candidates.size(); i++) {
                    if (checked[i]) selected.add(candidates.get(i));
                }
                dialog.dismiss();
                if (!selected.isEmpty()) {
                    runBatchDisable(selected);
                }
            }
        });

        updateUi.run();
        dialog.show();
        if (dialog.getWindow() != null) {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            int targetW = Math.min(Math.max(0, dm.widthPixels - (int) (32 * dm.density)), (int) (420 * dm.density));
            int targetH = (int) (dm.heightPixels * 0.80f);
            dialog.getWindow().setLayout(targetW, targetH);
        }
    }

    private void runBatchDisable(final List<Item> targets) {
        batchBusy = true;
        btnPreset.setEnabled(false);
        btnPreset.setText("Working...");

        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean hasRoot = rootAvailable || RootInstaller.checkRootIfAllowed(activity);
                rootAvailable = hasRoot;
                if (!hasRoot) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            batchBusy = false;
                            btnPreset.setEnabled(true);
                            btnPreset.setText("Debloat");
                            toast("Root required");
                        }
                    });
                    return;
                }

                int ok = 0;
                for (Item item : targets) {
                    RootInstaller.InstallResult res = forceDisablePackage(item.packageName);
                    if (res.success) {
                        item.enabled = false;
                        ok++;
                    }
                }

                final int finalOk = ok;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        batchBusy = false;
                        btnPreset.setEnabled(true);
                        btnPreset.setText("Debloat");
                        applyFilter();
                        toast("Disabled " + finalOk + "/" + targets.size() + " apps");
                        notifyAppsChanged();
                    }
                });
            }
        });
    }

    private void showEnableToolboxDialog() {
        final List<Item> candidates = getToolboxDisabledItems();
        if (candidates.isEmpty()) {
            toast("No apps disabled by Toolbox");
            return;
        }

        final boolean[] checked = new boolean[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            checked[i] = true;
        }

        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_debloat, null);
        final TextView tvTitle = view.findViewById(R.id.tv_debloat_title);
        final TextView tvSub = view.findViewById(R.id.tv_debloat_subtitle);
        final View presetRow = view.findViewById(R.id.debloat_preset_row);
        final ListView lvItems = view.findViewById(R.id.lv_debloat_items);
        final Button btnCancel = view.findViewById(R.id.btn_debloat_cancel);
        final Button btnApply = view.findViewById(R.id.btn_debloat_apply);

        tvTitle.setText("Enable Toolbox-Disabled Apps");
        presetRow.setVisibility(View.GONE);

        final Runnable updateUi = new Runnable() {
            @Override
            public void run() {
                int sel = 0;
                for (boolean b : checked) if (b) sel++;
                tvSub.setText(sel + " selected of " + candidates.size() + " disabled by Toolbox");
                btnApply.setText(sel > 0 ? ("Enable (" + sel + ")") : "Enable");
                btnApply.setEnabled(sel > 0);
                btnApply.setAlpha(sel > 0 ? 1f : 0.5f);
            }
        };

        final BaseAdapter listAdapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return candidates.size();
            }

            @Override
            public Object getItem(int position) {
                return candidates.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(final int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                android.widget.CheckBox cb;
                TextView tvName;
                TextView tvPkg;
                float d = getResources().getDisplayMetrics().density;
                if (convertView == null) {
                    row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                    int pv = (int) (8 * d);
                    int ph = (int) (6 * d);
                    row.setPadding(ph, pv, ph, pv);

                    cb = new android.widget.CheckBox(activity);
                    cb.setFocusable(false);
                    cb.setClickable(false);
                    if (android.os.Build.VERSION.SDK_INT >= 21) {
                        cb.setButtonTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#2ECC71")));
                    }
                    row.addView(cb);

                    LinearLayout texts = new LinearLayout(activity);
                    texts.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    tlp.leftMargin = (int) (6 * d);

                    tvName = new TextView(activity);
                    tvName.setTextColor(Color.parseColor("#F5F6F8"));
                    tvName.setTextSize(13f);
                    tvName.setSingleLine(true);
                    tvName.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    texts.addView(tvName);

                    tvPkg = new TextView(activity);
                    tvPkg.setTextColor(Color.parseColor("#8A909E"));
                    tvPkg.setTextSize(11f);
                    tvPkg.setSingleLine(true);
                    tvPkg.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    texts.addView(tvPkg);

                    row.addView(texts, tlp);
                    row.setTag(new Object[]{cb, tvName, tvPkg});
                } else {
                    row = (LinearLayout) convertView;
                    Object[] tag = (Object[]) row.getTag();
                    cb = (android.widget.CheckBox) tag[0];
                    tvName = (TextView) tag[1];
                    tvPkg = (TextView) tag[2];
                }
                Item it = candidates.get(position);
                cb.setChecked(checked[position]);
                tvName.setText(it.label);
                tvPkg.setText(it.packageName);
                return row;
            }
        };

        lvItems.setAdapter(listAdapter);
        lvItems.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View v, int position, long id) {
                checked[position] = !checked[position];
                listAdapter.notifyDataSetChanged();
                updateUi.run();
            }
        });

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(view)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        }

        btnCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });

        btnApply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                List<Item> selected = new ArrayList<>();
                for (int i = 0; i < candidates.size(); i++) {
                    if (checked[i]) selected.add(candidates.get(i));
                }
                dialog.dismiss();
                if (!selected.isEmpty()) {
                    runBatchEnable(selected);
                }
            }
        });

        updateUi.run();
        dialog.show();
        if (dialog.getWindow() != null) {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            int targetW = Math.min(Math.max(0, dm.widthPixels - (int) (32 * dm.density)), (int) (420 * dm.density));
            int targetH = (int) (dm.heightPixels * 0.80f);
            dialog.getWindow().setLayout(targetW, targetH);
        }
    }

    private void runBatchEnable(final List<Item> targets) {
        batchBusy = true;
        btnPreset.setEnabled(false);
        updateRestoreBar();

        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean hasRoot = rootAvailable || RootInstaller.checkRootIfAllowed(activity);
                rootAvailable = hasRoot;
                if (!hasRoot) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            batchBusy = false;
                            btnPreset.setEnabled(true);
                            updateRestoreBar();
                            toast("Root required");
                        }
                    });
                    return;
                }

                int ok = 0;
                for (Item item : targets) {
                    RootInstaller.InstallResult res = enablePackage(item.packageName);
                    if (res.success) {
                        item.enabled = true;
                        ok++;
                    }
                }

                final int finalOk = ok;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        batchBusy = false;
                        btnPreset.setEnabled(true);
                        applyFilter();
                        toast("Enabled " + finalOk + "/" + targets.size() + " apps");
                        notifyAppsChanged();
                    }
                });
            }
        });
    }

    private void openAppInfo(Item item, String tipMessage) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + item.packageName));
            startActivity(i);
            if (tipMessage != null && !tipMessage.isEmpty()) {
                toast(tipMessage);
            }
        } catch (Exception e) {
            toast("Cannot open App Info");
        }
    }

    private void showAppActionsDialog(final Item item) {
        if (item.busy || batchBusy) {
            return;
        }
        final List<String> labels = new ArrayList<>();
        final List<String> actions = new ArrayList<>();

        final Intent launchIntent = item.enabled
                ? getPackageManager().getLaunchIntentForPackage(item.packageName)
                : null;
        if (launchIntent != null) {
            labels.add("Open App");
            actions.add("open");
            labels.add("Open Floating");
            actions.add("floating");
        }
        if (!item.isProtected) {
            labels.add("Clear Cache");
            actions.add("clear_cache");
            labels.add("Clear Data / Storage");
            actions.add("clear_data");
            labels.add("Force Stop");
            actions.add("force_stop");
        }
        labels.add("App Info");
        actions.add("app_info");
        labels.add("Copy Package Name");
        actions.add("copy_pkg");

        new AlertDialog.Builder(activity)
                .setTitle(item.label)
                .setItems(labels.toArray(new CharSequence[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String action = actions.get(which);
                        if ("open".equals(action)) {
                            try {
                                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(launchIntent);
                            } catch (Exception e) {
                                toast("Cannot open " + item.label);
                            }
                        } else if ("floating".equals(action)) {
                            showFloatingSlotDialog(item);
                        } else if ("clear_cache".equals(action)) {
                            if (!rootAvailable) {
                                openAppInfo(item, "Open Storage to clear cache");
                                return;
                            }
                            String safe = item.packageName.replace("'", "'\\''");
                            String cmd = "pm clear --cache-only '" + safe
                                    + "' 2>/dev/null || rm -rf '/data/user/0/" + safe
                                    + "/cache/'* '/data/data/" + safe + "/cache/'*";
                            runQuickRootAction(item, cmd, "Cleared cache for " + item.label,
                                    "Open Storage to clear cache");
                        } else if ("clear_data".equals(action)) {
                            if (!rootAvailable) {
                                openAppInfo(item, "Open Storage to clear data");
                                return;
                            }
                            confirmClearData(item);
                        } else if ("force_stop".equals(action)) {
                            if (!rootAvailable) {
                                openAppInfo(item, "Tap Force stop in App Info");
                                return;
                            }
                            String safe = item.packageName.replace("'", "'\\''");
                            runQuickRootAction(item, "am force-stop '" + safe + "'",
                                    "Force stopped " + item.label,
                                    "Tap Force stop in App Info");
                        } else if ("app_info".equals(action)) {
                            openAppInfo(item, null);
                        } else if ("copy_pkg".equals(action)) {
                            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(ClipData.newPlainText("package", item.packageName));
                                toast("Copied: " + item.packageName);
                            }
                        }
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void notifyAppsChanged() { if (onAppsChanged != null) onAppsChanged.run(); }

    private void showFloatingSlotDialog(final Item item) {
        final String[] labels = {
                "Auto Cascade",
                "Reset (Fullscreen)"
        };
        final int[] slots = {
                FreeformHelper.SLOT_CASCADE,
                FreeformHelper.SLOT_FULLSCREEN
        };

        new AlertDialog.Builder(activity)
                .setTitle("Floating — " + item.label)
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        launchSingleFloating(item, slots[which]);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmClearData(final Item item) {
        new AlertDialog.Builder(activity)
                .setTitle("Clear Data for " + item.label + "?")
                .setMessage(item.packageName + "\n\nThis will delete all app data, settings, and logins.")
                .setPositiveButton("Clear Data", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String safe = item.packageName.replace("'", "'\\''");
                        runQuickRootAction(item, "pm clear '" + safe + "'",
                                "Cleared data for " + item.label,
                                "Open Storage to clear data");
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void runQuickRootAction(final Item item,
                                    final String shellCmd,
                                    final String successMsg,
                                    final String fallbackTip) {
        if (item.isProtected || item.busy || batchBusy) {
            return;
        }
        item.busy = true;
        adapter.notifyDataSetChanged();

        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean hasRoot = rootAvailable || RootInstaller.checkRootIfAllowed(activity);
                rootAvailable = hasRoot;
                if (!hasRoot) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            item.busy = false;
                            applyFilter();
                            openAppInfo(item, fallbackTip);
                        }
                    });
                    return;
                }
                final RootInstaller.InstallResult res = RootInstaller.runShell(shellCmd);

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        item.busy = false;
                        applyFilter();
                        if (res.success) {
                            toast(successMsg);
                        } else {
                            toast("Failed (" + res.message + ")");
                        }
                    }
                });
            }
        });
    }

    private void toast(String msg) {
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
    }

    private class AppAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return filteredItems.size();
        }

        @Override
        public Item getItem(int position) {
            return filteredItems.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            final ViewHolder h;
            if (convertView == null) {
                convertView = LayoutInflater.from(activity)
                        .inflate(R.layout.item_manage_app, parent, false);
                h = new ViewHolder();
                h.infoArea = convertView.findViewById(R.id.layout_app_info);
                h.cbMulti = convertView.findViewById(R.id.cb_multi);
                h.icon = convertView.findViewById(R.id.iv_app_icon);
                h.label = convertView.findViewById(R.id.tv_app_label);
                h.pkg = convertView.findViewById(R.id.tv_app_pkg);
                h.btnToggle = convertView.findViewById(R.id.btn_app_toggle);
                h.btnUninstall = convertView.findViewById(R.id.btn_app_uninstall);
                if (Build.VERSION.SDK_INT >= 21 && h.cbMulti != null) {
                    h.cbMulti.setButtonTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#2ECC71")));
                }
                convertView.setTag(h);
            } else {
                h = (ViewHolder) convertView.getTag();
            }

            final Item item = getItem(position);
            h.boundPkg = item.packageName;
            h.label.setText(item.label);

            final String badgeText;
            final int badgeColor;
            if (!item.enabled) {
                badgeText = "(DISABLED)";
                badgeColor = Color.parseColor("#F59E0B");
                h.label.setAlpha(0.6f);
            } else if (item.isProtected) {
                badgeText = "(LOCKED)";
                badgeColor = Color.parseColor("#6B7280");
                h.label.setAlpha(0.9f);
            } else if (item.isSystem) {
                badgeText = "(SYS)";
                badgeColor = Color.parseColor("#6B7280");
                h.label.setAlpha(1f);
            } else {
                badgeText = "(USER)";
                badgeColor = Color.parseColor("#38BDF8");
                h.label.setAlpha(1f);
            }
            h.pkg.setTag(item.packageName);
            setPackageWithBadge(h.pkg, item.packageName, badgeText, badgeColor);

            h.cbMulti.setVisibility(View.GONE);
            h.infoArea.setOnClickListener(null);
            h.infoArea.setClickable(false);
            h.infoArea.setLongClickable(true);
            h.infoArea.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    showAppActionsDialog(item);
                    return true;
                }
            });

            final boolean actionable = !item.isProtected && !item.busy && !batchBusy;
            final float btnAlpha = actionable ? 1f : 0.35f;

            if (item.busy) {
                h.btnToggle.setText("...");
                h.btnToggle.setBackgroundResource(R.drawable.bg_btn_secondary);
                h.btnToggle.setTextColor(Color.parseColor("#8A909E"));
            } else if (item.enabled) {
                h.btnToggle.setText("Disable");
                h.btnToggle.setBackgroundResource(R.drawable.bg_btn_secondary);
                h.btnToggle.setTextColor(Color.parseColor("#F59E0B"));
            } else {
                h.btnToggle.setText("Enable");
                h.btnToggle.setBackgroundResource(R.drawable.bg_btn_enable);
                h.btnToggle.setTextColor(Color.parseColor("#2ECC71"));
            }
            h.btnToggle.setEnabled(actionable);
            h.btnToggle.setAlpha(btnAlpha);
            h.btnToggle.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleApp(item, !item.enabled);
                }
            });

            h.btnUninstall.setText("Uninstall");
            h.btnUninstall.setBackgroundResource(R.drawable.bg_btn_danger);
            h.btnUninstall.setTextColor(Color.parseColor("#F87171"));
            h.btnUninstall.setEnabled(actionable);
            h.btnUninstall.setAlpha(btnAlpha);
            h.btnUninstall.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmUninstall(item);
                }
            });

            Drawable cached = iconCache.get(item.packageName);
            if (cached != null) {
                h.icon.setImageDrawable(cached);
            } else {
                h.icon.setImageResource(R.drawable.ic_header_apps);
                iconExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final Drawable d = getPackageManager().getApplicationIcon(item.packageName);
                            iconCache.put(item.packageName, d);
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (item.packageName.equals(h.boundPkg)) {
                                        h.icon.setImageDrawable(d);
                                    }
                                }
                            });
                        } catch (Exception ignored) {
                        }
                    }
                });
            }

            return convertView;
        }
    }

    private void setPackageWithBadge(final TextView tv, final String pkg, final String badge, final int badgeColor) {
        final String suffix = " " + badge;
        final int avail = tv.getWidth() - tv.getPaddingLeft() - tv.getPaddingRight();
        final CharSequence shownPkg;
        if (avail > 0) {
            float suffixWidth = tv.getPaint().measureText(suffix);
            float pkgAvail = Math.max(0f, avail - suffixWidth);
            shownPkg = TextUtils.ellipsize(pkg, tv.getPaint(), pkgAvail, TextUtils.TruncateAt.END);
        } else {
            shownPkg = pkg;
            tv.post(new Runnable() {
                @Override
                public void run() {
                    if (pkg.equals(tv.getTag()) && tv.getWidth() > 0) {
                        setPackageWithBadge(tv, pkg, badge, badgeColor);
                    }
                }
            });
        }
        SpannableStringBuilder sb = new SpannableStringBuilder(shownPkg);
        int start = sb.length();
        sb.append(suffix);
        sb.setSpan(new ForegroundColorSpan(badgeColor), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        tv.setText(sb);
    }

    private static class ViewHolder {
        String boundPkg;
        View infoArea;
        android.widget.CheckBox cbMulti;
        ImageView icon;
        TextView label;
        TextView pkg;
        Button btnToggle;
        Button btnUninstall;
    }
}
