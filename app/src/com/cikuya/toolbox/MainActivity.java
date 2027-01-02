package com.cikuya.toolbox;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int CONNECT_TIMEOUT_MS = 12000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final String USER_AGENT = "Toolbox/1.0.0";
    private static final int PRESET_DEFAULT = 0;
    private static final int PRESET_FHD = 1;
    private static final int PRESET_2K = 2;
    private static final int PRESET_CUSTOM = 3;
    private static final int PRESET_4K = 4;
    private static final int FHD_WIDTH = 1080;
    private static final int FHD_HEIGHT = 1920;
    private static final int FHD_DPI = 240;
    private static final int QHD_WIDTH = 1440;
    private static final int QHD_HEIGHT = 2560;
    private static final int QHD_DPI = 320;
    private static final int UHD_WIDTH = 2160;
    private static final int UHD_HEIGHT = 3840;
    private static final int UHD_DPI = 480;
    private static final String PREF_PENDING_DPI = "pending_dpi_confirm";
    private static final String PREF_RESTORE_TAB = "restore_active_tab";
    private static final String KEY_STATE_TAB = "state_active_tab";
    private static final String LAUNCHER_COMPONENT = "com.cikuya.launcher/com.cikuya.launcher.MainActivity";
    private static final String KBOARD_IME = "com.cikuya.keyboard/.KBoard";
    private static final String GBOARD_PKG = "com.google.android.inputmethod.latin";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService metaExecutor = Executors.newCachedThreadPool();

    private final List<AppEntry> apps = new ArrayList<>();
    private final List<CardViews> cardViews = new ArrayList<>();

    private static final int REQ_PICK_XAPK = 4101;
    private static final int REQ_PICK_CLONE_APK = 4102;
    private static final int TAB_HOME = 0;
    private static final int TAB_APPS = 1;
    private static final int TAB_MULTI = 2;
    private static final int TAB_DISPLAY = 3;
    private static final int TAB_ABOUT = 4;
    private static final int TAB_SUITE = 5;

    private View rootLayout;
    private LinearLayout listContainer;
    private TextView tvHomeTitle;
    private TextView tvSubtitle;
    private TextView tvSuiteSubtitle;
    private TextView tvHomeFooter;
    private Button btnInstallAll;
    private ImageButton btnRefresh;
    private LinearLayout aioGroupA;
    private LinearLayout aioGroupB;
    private LinearLayout aioRow1;
    private LinearLayout aioRow2;
    private LinearLayout aioRow3;
    private LinearLayout aioRow4;

    private View[] tabViews;
    private int activeTab = TAB_HOME;
    private boolean lastBuiltWide = false;

    private AppsTab appsTab;
    private MultiTab multiTab;
    private DisplayTab displayTab;
    private AboutTab aboutTab;

    private volatile boolean rootChecked = false;
    private volatile boolean rootAvailable = false;
    private volatile boolean batchRunning = false;
    private AlertDialog activeDisplayDialog = null;
    private AlertDialog activeConfirmDialog = null;

    private static class CardViews {
        View iconBox;
        ImageView icon;
        TextView name;
        TextView status;
        Button action;
        View progressContainer;
        ProgressBar progressBar;
        TextView progressText;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        rootLayout = findViewById(R.id.root_layout);
        if (Build.VERSION.SDK_INT >= 35 && rootLayout != null) {
            final int pl = rootLayout.getPaddingLeft();
            final int pt = rootLayout.getPaddingTop();
            final int pr = rootLayout.getPaddingRight();
            final int pb = rootLayout.getPaddingBottom();
            rootLayout.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int top = insets.getSystemWindowInsetTop();
                    int bottom = insets.getSystemWindowInsetBottom();
                    int left = insets.getSystemWindowInsetLeft();
                    int right = insets.getSystemWindowInsetRight();
                    v.setPadding(pl + left, pt + top, pr + right, pb + bottom);
                    return insets;
                }
            });
        }

        listContainer = findViewById(R.id.list_container);
        tvHomeTitle = findViewById(R.id.tv_home_title);
        tvSubtitle = findViewById(R.id.tv_subtitle);
        tvSuiteSubtitle = findViewById(R.id.tv_suite_subtitle);
        tvHomeFooter = findViewById(R.id.tv_home_footer);
        btnInstallAll = findViewById(R.id.btn_install_all);
        btnRefresh = findViewById(R.id.btn_refresh);
        aioGroupA = findViewById(R.id.aio_group_a);
        aioGroupB = findViewById(R.id.aio_group_b);
        aioRow1 = findViewById(R.id.aio_row_1);
        aioRow2 = findViewById(R.id.aio_row_2);
        aioRow3 = findViewById(R.id.aio_row_3);
        aioRow4 = findViewById(R.id.aio_row_4);

        tabViews = new View[]{
                findViewById(R.id.view_tab_home),
                findViewById(R.id.view_tab_apps),
                findViewById(R.id.view_tab_multi),
                findViewById(R.id.view_tab_display),
                findViewById(R.id.view_tab_about),
                findViewById(R.id.view_tab_suite)
        };

        View.OnClickListener backHome = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(TAB_HOME);
            }
        };
        int[] backIds = {
                R.id.btn_back_suite,
                R.id.btn_back_apps,
                R.id.btn_back_multi,
                R.id.btn_back_display,
                R.id.btn_back_about
        };
        for (int id : backIds) {
            View b = findViewById(id);
            if (b != null) b.setOnClickListener(backHome);
        }
        View btnAboutIcon = findViewById(R.id.btn_about_icon);
        if (btnAboutIcon != null) {
            btnAboutIcon.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectTab(TAB_ABOUT);
                }
            });
        }

        initAppList();
        lastBuiltWide = isWideLandscape();
        buildCards();
        updateNavigationLayout();

        appsTab = new AppsTab(this, tabViews[TAB_APPS], new Runnable() {
            @Override
            public void run() {
                if (multiTab != null) multiTab.refresh();
                refreshInstalledStatus();
                renderAll();
            }
        });
        multiTab = new MultiTab(this, tabViews[TAB_MULTI], new MultiTab.RootProvider() {
            @Override
            public boolean isRootAvailable() {
                return rootAvailable;
            }

            @Override
            public void setRootAvailable(boolean available) {
                rootAvailable = available;
            }

            @Override
            public void goToHome() {
                selectTab(TAB_HOME);
            }
        });
        displayTab = new DisplayTab(this, tabViews[TAB_DISPLAY], new DisplayTab.Host() {
            @Override
            public boolean isRootAvailable() {
                return rootAvailable;
            }

            @Override
            public void applyDisplay(DisplayHelper.DisplayState prev, int preset,
                                     int customW, int customH, int customDpi,
                                     int rotationMode, Button triggerButton) {
                applyDisplayPresetAndRotation(prev, preset, customW, customH, customDpi,
                        rotationMode, null, triggerButton);
            }
        });
        aboutTab = new AboutTab(this, tabViews[TAB_ABOUT]);

        findViewById(R.id.tile_clone).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ApkCloner.showSourceDialog(MainActivity.this, REQ_PICK_CLONE_APK, new ApkCloner.OnCompleteListener() {
                    @Override
                    public void onComplete(boolean success) {
                        if (success) refreshAllAfterPackageChange();
                    }
                });
            }
        });

        findViewById(R.id.tile_xapk).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LocalFilePicker.showPackages(MainActivity.this, "Install APK / XAPK",
                        new String[]{".xapk", ".apks", ".apkm", ".apk"},
                        new LocalFilePicker.OnFilePickedListener() {
                            @Override
                            public void onFilePicked(java.io.File file, boolean isTempCopy) {
                                XapkInstaller.showDialogForUri(MainActivity.this,
                                        Uri.fromFile(file), new XapkInstaller.OnCompleteListener() {
                                            @Override
                                            public void onComplete(boolean success) {
                                                if (success) refreshAllAfterPackageChange();
                                            }
                                        });
                            }
                        });
            }
        });

        findViewById(R.id.tile_multi).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(TAB_MULTI);
            }
        });

        findViewById(R.id.tile_suite).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(TAB_SUITE);
            }
        });

        findViewById(R.id.tile_apps).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(TAB_APPS);
            }
        });

        findViewById(R.id.tile_display).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(TAB_DISPLAY);
            }
        });

        findViewById(R.id.tile_debloat).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(TAB_APPS);
                if (appsTab != null) appsTab.openDebloat();
            }
        });

        findViewById(R.id.tile_terminal).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, com.cikuya.terminal.Term.class));
            }
        });

        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (batchRunning) return;
                refreshInstalledStatus();
                renderAll();
                fetchLatestReleases();
        if (aboutTab != null) aboutTab.checkSilentlyIfEnabled();
                if (appsTab != null) appsTab.refresh();
                if (multiTab != null) multiTab.refresh();
                if (displayTab != null) displayTab.refresh();
            }
        });

        btnInstallAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (batchRunning) return;
                installAllPending();
            }
        });

        View homeTitleBlock = findViewById(R.id.home_title_block);
        if (homeTitleBlock != null) {
            homeTitleBlock.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showRootAccessDialog(true);
                }
            });
        }

        int initialTab = TAB_HOME;
        if (savedInstanceState != null) {
            initialTab = savedInstanceState.getInt(KEY_STATE_TAB, TAB_HOME);
        } else {
            int savedRestore = getSharedPreferences("toolbox_prefs", MODE_PRIVATE).getInt(PREF_RESTORE_TAB, -1);
            if (savedRestore >= TAB_HOME && savedRestore <= TAB_SUITE) {
                initialTab = savedRestore;
                getSharedPreferences("toolbox_prefs", MODE_PRIVATE).edit().remove(PREF_RESTORE_TAB).apply();
            }
        }
        selectTab(initialTab);

        String rootMode = RootInstaller.getRootMode(this);
        if (RootInstaller.MODE_ALLOW.equals(rootMode)) {
            checkRootAsync();
        } else if (RootInstaller.MODE_SKIP.equals(rootMode)) {
            rootAvailable = false;
            rootChecked = true;
            updateSubtitle();
        } else {
            rootAvailable = false;
            rootChecked = true;
            updateSubtitle();
            if (RootInstaller.hasSuBinary()) {
                showRootAccessDialog(false);
            }
        }
        refreshInstalledStatus();
        renderAll();
        fetchLatestReleases();
        if (aboutTab != null) aboutTab.checkSilentlyIfEnabled();

        if (DisplayHelper.getRotationMode(this) != DisplayHelper.ROTATION_AUTO && DisplayHelper.hasOverlayPermission(this)) {
            DisplayHelper.syncRotationService(this, true);
        }
        handleIncomingPackageIntent(getIntent());
    }

    private boolean isWideLandscape() {
        Configuration cfg = getResources().getConfiguration();
        return cfg.orientation == Configuration.ORIENTATION_LANDSCAPE && cfg.screenWidthDp >= 640;
    }

    private void selectTab(int tabIdx) {
        if (tabViews == null || tabIdx < 0 || tabIdx >= tabViews.length) tabIdx = TAB_HOME;
        activeTab = tabIdx;
        for (int i = 0; i < tabViews.length; i++) {
            tabViews[i].setVisibility(i == tabIdx ? View.VISIBLE : View.GONE);
        }
        if (tabIdx == TAB_MULTI && multiTab != null) {
            multiTab.refresh();
        } else if (tabIdx == TAB_DISPLAY && displayTab != null) {
            displayTab.refresh();
        } else if (tabIdx == TAB_SUITE) {
            refreshInstalledStatus();
            renderAll();
        }
    }

    private void updateNavigationLayout() {
        updateNavigationLayout(getResources().getConfiguration());
    }

    private void updateNavigationLayout(Configuration cfg) {
        boolean wide = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE && cfg.screenWidthDp >= 640;
        updateAioGridLayout(wide, cfg);
        if (wide != lastBuiltWide) {
            lastBuiltWide = wide;
            buildCards();
            renderAll();
        }
        if (rootLayout != null) {
            rootLayout.requestLayout();
        }
    }

    private void updateAioGridLayout(boolean landscape, Configuration cfg) {
        if (aioGroupA == null || aioGroupB == null
                || aioRow1 == null || aioRow2 == null
                || aioRow3 == null || aioRow4 == null) {
            return;
        }
        float d = getResources().getDisplayMetrics().density;
        boolean compact = !landscape && cfg.screenHeightDp > 0 && cfg.screenHeightDp < 700;

        int gap = (int) ((compact ? 8 : 12) * d);
        int halfGap = gap / 2;

        View aioGrid = findViewById(R.id.aio_grid);
        if (aioGrid != null) {
            int ph = (int) ((compact ? 12 : 16) * d);
            int pt = (int) ((compact ? 8 : 14) * d);
            int pb = (int) ((compact ? 6 : 10) * d);
            aioGrid.setPadding(ph, pt, ph, pb);
        }
        View homeHeader = findViewById(R.id.home_header);
        if (homeHeader != null) {
            int ph = (int) (18 * d);
            int pt = (int) ((compact ? 10 : 16) * d);
            int pb = (int) ((compact ? 8 : 12) * d);
            homeHeader.setPadding(ph, pt, ph, pb);
        }
        if (tvHomeFooter != null) {
            tvHomeFooter.setPadding(0, (int) ((compact ? 2 : 4) * d), 0, (int) ((compact ? 8 : 14) * d));
        }

        LinearLayout.LayoutParams gbLp = (LinearLayout.LayoutParams) aioGroupB.getLayoutParams();
        gbLp.topMargin = gap;
        aioGroupB.setLayoutParams(gbLp);

        aioGroupA.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        aioGroupB.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);

        applyRowLayout(aioRow1, landscape, false, halfGap, gap);
        applyRowLayout(aioRow2, landscape, true, halfGap, gap);
        applyRowLayout(aioRow3, landscape, false, halfGap, gap);
        applyRowLayout(aioRow4, landscape, true, halfGap, gap);

        int badgePx = (int) ((compact ? 52 : 76) * d);
        int iconPx = (int) ((compact ? 28 : 40) * d);
        int labelGapPx = (int) ((compact ? 7 : 16) * d);
        int padPx = (int) ((compact ? 8 : 12) * d);
        float labelSp = compact ? 14f : 18f;
        int minHPx = (int) ((compact ? 0 : 110) * d);
        int[] tileIds = {
                R.id.tile_multi, R.id.tile_clone, R.id.tile_xapk, R.id.tile_suite,
                R.id.tile_apps, R.id.tile_debloat, R.id.tile_display, R.id.tile_terminal
        };
        for (int id : tileIds) {
            View v = findViewById(id);
            if (!(v instanceof LinearLayout)) continue;
            LinearLayout tile = (LinearLayout) v;
            tile.setMinimumHeight(minHPx);
            tile.setPadding(padPx, padPx, padPx, padPx);
            if (tile.getChildCount() >= 2) {
                View badge = tile.getChildAt(0);
                LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) badge.getLayoutParams();
                blp.width = badgePx;
                blp.height = badgePx;
                badge.setLayoutParams(blp);
                if (badge instanceof android.view.ViewGroup && ((android.view.ViewGroup) badge).getChildCount() > 0) {
                    View icon = ((android.view.ViewGroup) badge).getChildAt(0);
                    android.view.ViewGroup.LayoutParams ilp = icon.getLayoutParams();
                    ilp.width = iconPx;
                    ilp.height = iconPx;
                    icon.setLayoutParams(ilp);
                }
                View lbl = tile.getChildAt(1);
                if (lbl instanceof TextView) {
                    TextView tv = (TextView) lbl;
                    tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, labelSp);
                    LinearLayout.LayoutParams tlp = (LinearLayout.LayoutParams) tv.getLayoutParams();
                    tlp.topMargin = labelGapPx;
                    tv.setLayoutParams(tlp);
                }
            }
        }
    }

    private void applyRowLayout(LinearLayout row, boolean landscape, boolean isSecond, int halfGap, int gap) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) row.getLayoutParams();
        if (landscape) {
            lp.width = 0;
            lp.height = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
            lp.weight = 1f;
            lp.topMargin = 0;
            lp.leftMargin = isSecond ? halfGap : 0;
            lp.rightMargin = isSecond ? 0 : halfGap;
        } else {
            lp.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = 0;
            lp.weight = 1f;
            lp.topMargin = isSecond ? gap : 0;
            lp.leftMargin = 0;
            lp.rightMargin = 0;
        }
        row.setLayoutParams(lp);
    }

    private void refreshAllAfterPackageChange() {
        refreshInstalledStatus();
        renderAll();
        if (appsTab != null) appsTab.refresh();
        if (multiTab != null) multiTab.refresh();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_XAPK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            XapkInstaller.showDialogForUri(this, data.getData(), new XapkInstaller.OnCompleteListener() {
                @Override
                public void onComplete(boolean success) {
                    if (success) refreshAllAfterPackageChange();
                }
            });
        } else if (requestCode == REQ_PICK_CLONE_APK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            ApkCloner.showCloneDialog(this, data.getData(), null, new ApkCloner.OnCompleteListener() {
                @Override
                public void onComplete(boolean success) {
                    if (success) refreshAllAfterPackageChange();
                }
            });
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(KEY_STATE_TAB, activeTab);
    }

    @Override
    public void onBackPressed() {
        if (activeTab != TAB_HOME) {
            selectTab(TAB_HOME);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingPackageIntent(intent);
    }

    private void handleIncomingPackageIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
            return;
        }
        Uri uri = intent.getData();
        if (uri == null) return;
        intent.setAction(null);
        XapkInstaller.showDialogForUri(this, uri, new XapkInstaller.OnCompleteListener() {
            @Override
            public void onComplete(boolean success) {
                if (success) {
                    refreshInstalledStatus();
                    renderAll();
                }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshInstalledStatus();
        renderAll();
        if (appsTab != null) appsTab.onResume();
        if (multiTab != null) multiTab.refresh();
        if (displayTab != null) displayTab.refresh();
        if (DisplayHelper.getRotationMode(this) != DisplayHelper.ROTATION_AUTO && DisplayHelper.hasOverlayPermission(this)) {
            DisplayHelper.syncRotationService(this, true);
        }
        restorePendingConfirmDialogIfAny();
        LocalFilePicker.notifyStoragePermissionChanged();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == LocalFilePicker.REQ_STORAGE_PERMISSION) {
            LocalFilePicker.notifyStoragePermissionChanged();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateNavigationLayout(newConfig);
        updateSubtitle();
        if (multiTab != null) multiTab.onOrientationChanged();
        if (displayTab != null) displayTab.onOrientationChanged();
        if (activeDisplayDialog != null && activeDisplayDialog.isShowing()) {
            applyResponsiveDialogWidth(activeDisplayDialog);
        }
        if (activeConfirmDialog != null && activeConfirmDialog.isShowing()) {
            applyResponsiveDialogWidth(activeConfirmDialog);
        }
    }

    @Override
    protected void onDestroy() {
        dismissConfirmDialogOnly();
        if (appsTab != null) appsTab.destroy();
        if (multiTab != null) multiTab.destroy();
        if (displayTab != null) displayTab.destroy();
        if (aboutTab != null) aboutTab.destroy();
        executor.shutdownNow();
        metaExecutor.shutdownNow();
        super.onDestroy();
    }

    private void initAppList() {
        apps.clear();
        apps.add(new AppEntry(
                "Launcher",
                "cikuya007/launcher",
                "launcher.apk",
                "com.cikuya.launcher",
                "v1.0.0",
                3521198L,
                R.drawable.ic_app_launcher,
                false,
                true));
        apps.add(new AppEntry(
                "Keyboard",
                "cikuya007/keyboard",
                "keyboard.apk",
                "com.cikuya.keyboard",
                "v1.0.0",
                70585L,
                R.drawable.ic_app_keyboard,
                true));
        apps.add(new AppEntry(
                "Notepad",
                "cikuya007/notepad",
                "notepad.apk",
                "com.cikuya.notepad",
                "v1.0.0",
                1271723L,
                R.drawable.ic_app_notepad,
                false));
        apps.add(new AppEntry(
                "Browser",
                "cikuya007/browser",
                "browser.apk",
                "com.cikuya.browser",
                "v1.0.0",
                6520516L,
                R.drawable.ic_app_browser,
                false));
    }

    private void buildCards() {
        listContainer.removeAllViews();
        cardViews.clear();
        LayoutInflater inflater = LayoutInflater.from(this);
        boolean wide = isWideLandscape();
        float d = getResources().getDisplayMetrics().density;
        int gap = (int) (10 * d);
        LinearLayout currentRow = null;

        for (int i = 0; i < apps.size(); i++) {
            final int index = i;
            View card = inflater.inflate(R.layout.item_app, listContainer, false);
            CardViews cv = new CardViews();
            cv.iconBox = card.findViewById(R.id.icon_box);
            cv.icon = card.findViewById(R.id.iv_icon);
            cv.name = card.findViewById(R.id.tv_name);
            cv.status = card.findViewById(R.id.tv_status);
            cv.action = card.findViewById(R.id.btn_action);
            cv.progressContainer = card.findViewById(R.id.progress_container);
            cv.progressBar = card.findViewById(R.id.progress_bar);
            cv.progressText = card.findViewById(R.id.tv_progress);

            cv.action.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onCardAction(apps.get(index));
                }
            });

            cardViews.add(cv);
            if (wide) {
                if (i % 2 == 0) {
                    currentRow = new LinearLayout(this);
                    currentRow.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (i > 0) rlp.topMargin = gap;
                    listContainer.addView(currentRow, rlp);
                }
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i % 2 == 0) clp.rightMargin = gap / 2;
                else clp.leftMargin = gap / 2;
                currentRow.addView(card, clp);
            } else {
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) clp.topMargin = (int) (8 * d);
                listContainer.addView(card, clp);
            }
        }
    }

    private void showRootAccessDialog(final boolean manual) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_root_access, null);
        final CheckBox cbDontAsk = view.findViewById(R.id.cb_root_dont_ask);
        final Button btnSkip = view.findViewById(R.id.btn_root_skip);
        final Button btnGrant = view.findViewById(R.id.btn_root_grant);

        if (manual) {
            boolean granted = rootAvailable || RootInstaller.MODE_ALLOW.equals(RootInstaller.getRootMode(this));
            cbDontAsk.setChecked(granted || RootInstaller.isRootSkipped(this));
            if (granted) {
                btnGrant.setText("Granted");
            }
        }

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(view)
                .setCancelable(true)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        btnSkip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (cbDontAsk.isChecked()) {
                    RootInstaller.setRootMode(MainActivity.this, RootInstaller.MODE_SKIP);
                } else if (manual) {
                    RootInstaller.setRootMode(MainActivity.this, RootInstaller.MODE_ASK);
                }
                rootAvailable = false;
                rootChecked = true;
                renderAll();
                dialog.dismiss();
            }
        });

        btnGrant.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                btnGrant.setEnabled(false);
                btnSkip.setEnabled(false);
                metaExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        final boolean hasRoot = RootInstaller.checkRootAvailable();
                        if (hasRoot) {
                            RootInstaller.setRootMode(MainActivity.this, RootInstaller.MODE_ALLOW);
                        } else if (cbDontAsk.isChecked()) {
                            RootInstaller.setRootMode(MainActivity.this, RootInstaller.MODE_SKIP);
                        }
                        rootAvailable = hasRoot;
                        rootChecked = true;
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                renderAll();
                                dialog.dismiss();
                                toast(hasRoot ? "Root access granted" : "Root access denied or unavailable");
                            }
                        });
                    }
                });
            }
        });

        dialog.show();
        applyResponsiveDialogWidth(dialog);
    }

    private void checkRootAsync() {
        if (RootInstaller.isRootSkipped(this)) {
            rootAvailable = false;
            rootChecked = true;
            renderAll();
            return;
        }
        metaExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean hasRoot = RootInstaller.checkRootIfAllowed(MainActivity.this);
                rootAvailable = hasRoot;
                rootChecked = true;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        renderAll();
                    }
                });
            }
        });
    }

    private void applyResponsiveDialogWidth(AlertDialog dialog) {
        if (dialog.getWindow() == null) return;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int margin = (int) (32 * dm.density);
        int maxW = (int) (360 * dm.density);
        int minW = (int) (260 * dm.density);
        int avail = Math.max(0, dm.widthPixels - margin);
        int targetW = (avail < minW) ? avail : Math.min(avail, maxW);
        dialog.getWindow().setLayout(targetW, WindowManager.LayoutParams.WRAP_CONTENT);
    }

    private void applyDisplayPresetAndRotation(final DisplayHelper.DisplayState prev,
                                               final int preset,
                                               final int customW,
                                               final int customH,
                                               final int customDpi,
                                               final int rotationMode,
                                               final AlertDialog sourceDialog,
                                               final Button btnApply) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean useRoot = rootAvailable || RootInstaller.checkRootIfAllowed(MainActivity.this);
                rootAvailable = useRoot;

                final boolean locking = (rotationMode != DisplayHelper.ROTATION_AUTO);
                final boolean needOverlayPrompt = locking
                        && !DisplayHelper.hasOverlayPermission(MainActivity.this)
                        && !useRoot
                        && !DisplayHelper.hasWriteSettings(MainActivity.this);

                final DisplayHelper.Result rotRes;
                if (needOverlayPrompt) {
                    DisplayHelper.setRotationModePref(MainActivity.this, rotationMode);
                    String lockName = rotationMode == DisplayHelper.ROTATION_PORTRAIT ? "portrait" : "landscape";
                    rotRes = new DisplayHelper.Result(true, true, "Overlay", "Allow \"Display over other apps\" for " + lockName + " lock");
                } else {
                    rotRes = DisplayHelper.setRotationMode(MainActivity.this, rotationMode, useRoot);
                }

                final int targetW;
                final int targetH;
                final int targetDpi;
                final String presetLabel;
                final DisplayHelper.Result dispRes;
                boolean changedResolution = false;

                if (preset == PRESET_FHD) {
                    targetW = FHD_WIDTH;
                    targetH = FHD_HEIGHT;
                    targetDpi = FHD_DPI;
                    presetLabel = "Full HD (1080p)";
                    changedResolution = (prev.portraitWidth != targetW || prev.portraitHeight != targetH || prev.dpi != targetDpi);
                    dispRes = DisplayHelper.apply(MainActivity.this, targetW, targetH, targetDpi, useRoot);
                } else if (preset == PRESET_2K) {
                    targetW = QHD_WIDTH;
                    targetH = QHD_HEIGHT;
                    targetDpi = QHD_DPI;
                    presetLabel = "2K (1440p)";
                    changedResolution = (prev.portraitWidth != targetW || prev.portraitHeight != targetH || prev.dpi != targetDpi);
                    dispRes = DisplayHelper.apply(MainActivity.this, targetW, targetH, targetDpi, useRoot);
                } else if (preset == PRESET_4K) {
                    targetW = UHD_WIDTH;
                    targetH = UHD_HEIGHT;
                    targetDpi = UHD_DPI;
                    presetLabel = "4K (2160p)";
                    changedResolution = (prev.portraitWidth != targetW || prev.portraitHeight != targetH || prev.dpi != targetDpi);
                    dispRes = DisplayHelper.apply(MainActivity.this, targetW, targetH, targetDpi, useRoot);
                } else if (preset == PRESET_CUSTOM) {
                    targetW = customW;
                    targetH = customH;
                    targetDpi = customDpi;
                    presetLabel = targetW + "x" + targetH + " (" + targetDpi + " DPI)";
                    changedResolution = (prev.portraitWidth != targetW || prev.portraitHeight != targetH || prev.dpi != targetDpi);
                    dispRes = DisplayHelper.apply(MainActivity.this, targetW, targetH, targetDpi, useRoot);
                } else {
                    targetW = 0;
                    targetH = 0;
                    targetDpi = 0;
                    presetLabel = "Default";
                    changedResolution = DisplayHelper.hasDisplayOverride(MainActivity.this);
                    dispRes = DisplayHelper.reset(MainActivity.this, useRoot);
                }

                final boolean finalChangedResolution = changedResolution;
                if (dispRes.success && dispRes.instant && finalChangedResolution) {
                    savePendingDisplayConfirm(prev, preset, targetW, targetH, targetDpi, dispRes.method);
                }
                if (dispRes.success) {
                    DisplayHelper.applyAnimationScales(MainActivity.this, useRoot);
                }
                if (useRoot && dispRes.success && dispRes.instant) {
                    DisplayHelper.restartSystemUi();
                }
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        btnApply.setEnabled(true);
                        updateSubtitle();

                        if (needOverlayPrompt && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            String lockName = rotationMode == DisplayHelper.ROTATION_PORTRAIT ? "portrait" : "landscape";
                            toast("Allow \"Display over other apps\" for " + lockName + " lock");
                            try {
                                Intent perm = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:" + getPackageName()));
                                startActivity(perm);
                            } catch (Exception ignored) {
                            }
                        }

                        if (!dispRes.success) {
                            clearPendingDisplayConfirm();
                            toast("Failed: " + dispRes.message);
                            return;
                        }
                        if (!rotRes.success && locking) {
                            toast("Rotation failed: " + rotRes.message);
                        }

                        try {
                            if (sourceDialog != null && sourceDialog.isShowing()) {
                                sourceDialog.dismiss();
                            }
                        } catch (Exception ignored) {
                        }
                        if (displayTab != null) displayTab.refresh();
                        if (dispRes.instant && finalChangedResolution) {
                            showConfirmRevertDialog(prev, preset, targetW, targetH, targetDpi, dispRes.method);
                        } else {
                            DisplayHelper.saveDisplayPreset(MainActivity.this, preset, targetW, targetH, targetDpi);
                            String rotLabel = rotationMode == DisplayHelper.ROTATION_LANDSCAPE
                                    ? "Landscape"
                                    : (rotationMode == DisplayHelper.ROTATION_PORTRAIT ? "Portrait" : "Auto");
                            toast("Applied " + presetLabel + " • " + rotLabel);
                        }
                    }
                });
            }
        });
    }

    private void savePendingDisplayConfirm(DisplayHelper.DisplayState prev,
                                           int preset, int newW, int newH, int newDpi, String method) {
        String raw = prev.portraitWidth + "|" + prev.portraitHeight + "|" + prev.dpi
                + "|" + preset + "|" + newW + "|" + newH + "|" + newDpi
                + "|" + (method != null ? method.replace("|", " ") : "wm");
        getSharedPreferences("toolbox_prefs", MODE_PRIVATE)
                .edit()
                .putString(PREF_PENDING_DPI, raw)
                .putInt(PREF_RESTORE_TAB, activeTab)
                .commit();
    }

    private void clearPendingDisplayConfirm() {
        getSharedPreferences("toolbox_prefs", MODE_PRIVATE)
                .edit()
                .remove(PREF_PENDING_DPI)
                .commit();
    }

    private void restorePendingConfirmDialogIfAny() {
        if (activeConfirmDialog != null && activeConfirmDialog.isShowing()) {
            return;
        }
        String raw = getSharedPreferences("toolbox_prefs", MODE_PRIVATE)
                .getString(PREF_PENDING_DPI, null);
        if (raw == null || raw.isEmpty()) {
            return;
        }
        String[] parts = raw.split("\\|", -1);
        if (parts.length < 8) {
            clearPendingDisplayConfirm();
            return;
        }
        try {
            DisplayHelper.DisplayState prev = new DisplayHelper.DisplayState(
                    Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
            int preset = Integer.parseInt(parts[3]);
            int newW = Integer.parseInt(parts[4]);
            int newH = Integer.parseInt(parts[5]);
            int newDpi = Integer.parseInt(parts[6]);
            String method = parts[7];
            showConfirmRevertDialog(prev, preset, newW, newH, newDpi, method);
        } catch (Throwable t) {
            clearPendingDisplayConfirm();
        }
    }

    private void showConfirmRevertDialog(final DisplayHelper.DisplayState prev,
                                         final int preset,
                                         final int newW, final int newH, final int newDpi,
                                         final String method) {
        if (isFinishing() || (Build.VERSION.SDK_INT >= 17 && isDestroyed())) {
            return;
        }
        dismissConfirmDialogOnly();
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_confirm_dpi, null);
        final TextView tvInfo = view.findViewById(R.id.tv_confirm_info);
        final TextView tvCountdown = view.findViewById(R.id.tv_confirm_countdown);
        final Button btnKeep = view.findViewById(R.id.btn_confirm_keep);
        final Button btnRevert = view.findViewById(R.id.btn_confirm_revert);

        if (preset == PRESET_DEFAULT) {
            tvInfo.setText("Applied Default display settings");
        } else {
            tvInfo.setText("Applied " + newW + "x" + newH + " • " + newDpi + " DPI");
        }
        tvCountdown.setText("Tap Keep to save or Revert to restore");

        final AlertDialog confirmDialog = new AlertDialog.Builder(this)
                .setView(view)
                .setCancelable(false)
                .create();
        confirmDialog.setCanceledOnTouchOutside(false);
        if (confirmDialog.getWindow() != null) {
            confirmDialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        activeConfirmDialog = confirmDialog;

        btnKeep.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearPendingDisplayConfirm();
                dismissConfirmDialogOnly();
                DisplayHelper.saveDisplayPreset(MainActivity.this, preset, newW, newH, newDpi);
                toast(preset == PRESET_DEFAULT
                        ? "Kept Default display settings"
                        : ("Kept " + newW + "x" + newH + " • " + newDpi + " DPI"));
            }
        });

        btnRevert.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearPendingDisplayConfirm();
                dismissConfirmDialogOnly();
                performRevert(prev);
            }
        });

        try {
            confirmDialog.show();
            applyResponsiveDialogWidth(confirmDialog);
        } catch (Throwable ignored) {
            activeConfirmDialog = null;
        }
    }

    private void performRevert(final DisplayHelper.DisplayState prev) {
        getSharedPreferences("toolbox_prefs", MODE_PRIVATE)
                .edit()
                .putInt(PREF_RESTORE_TAB, activeTab)
                .commit();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean useRoot = rootAvailable || RootInstaller.checkRootIfAllowed(MainActivity.this);
                rootAvailable = useRoot;
                final DisplayHelper.Result res = DisplayHelper.apply(
                        MainActivity.this, prev.portraitWidth, prev.portraitHeight, prev.dpi, useRoot);
                if (useRoot && res.success && res.instant) {
                    DisplayHelper.restartSystemUi();
                }
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (res.success) {
                            toast("Reverted to " + prev.portraitWidth + "x" + prev.portraitHeight + " • " + prev.dpi + " DPI");
                        } else {
                            toast("Revert failed: " + res.message);
                        }
                    }
                });
            }
        });
    }

    private void dismissConfirmDialogOnly() {
        if (activeConfirmDialog != null) {
            try {
                if (activeConfirmDialog.isShowing()) {
                    activeConfirmDialog.dismiss();
                }
            } catch (Exception ignored) {
            }
            activeConfirmDialog = null;
        }
    }

    private void refreshInstalledStatus() {
        PackageManager pm = getPackageManager();
        for (AppEntry app : apps) {
            try {
                PackageInfo info = pm.getPackageInfo(app.packageName, 0);
                app.installed = true;
                app.installedVersion = info.versionName;
            } catch (PackageManager.NameNotFoundException e) {
                app.installed = false;
                app.installedVersion = null;
            }
        }
    }

    private void fetchLatestReleases() {
        if (tvSuiteSubtitle != null) {
            tvSuiteSubtitle.setText("Checking latest releases...");
        }
        final int[] remaining = {apps.size()};
        for (final AppEntry app : apps) {
            metaExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        String repoUrl = "https://github.com/" + app.repo;
                        String tag = AboutTab.fetchLatestReleaseTag(repoUrl, "Toolbox/1.0");
                        if (tag != null && !tag.isEmpty()) {
                            app.latestTag = tag;
                            app.downloadUrl = repoUrl + "/releases/download/" + tag + "/" + app.assetName;
                        }
                    } catch (Exception ignored) {
                        // Fallback to built-in direct release URL
                    }
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            remaining[0]--;
                            if (remaining[0] <= 0) {
                                updateSubtitle();
                            }
                            renderAll();
                        }
                    });
                }
            });
        }
    }

    private void updateSubtitle() {
        DisplayHelper.DisplayState ds = DisplayHelper.getCurrentDisplay(this);
        String abi = (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0)
                ? Build.SUPPORTED_ABIS[0] : Build.CPU_ABI;
        int fps = 60;
        try {
            android.view.Display disp = (Build.VERSION.SDK_INT >= 30)
                    ? getDisplay()
                    : getWindowManager().getDefaultDisplay();
            if (disp != null && disp.getRefreshRate() > 0f) {
                fps = Math.round(disp.getRefreshRate());
            }
        } catch (Throwable ignored) {
        }
        if (tvSubtitle != null) {
            String base = ds.portraitWidth + "×" + ds.portraitHeight + " · " + ds.dpi + " DPI · " + fps + " FPS";
            if (rootChecked && rootAvailable) {
                android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(base + " · Root");
                int start = sb.length() - 4;
                sb.setSpan(new android.text.style.ForegroundColorSpan(Color.parseColor("#2ECC71")),
                        start, sb.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                        start, sb.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                tvSubtitle.setText(sb);
            } else {
                tvSubtitle.setText(base);
            }
        }
        if (tvSuiteSubtitle != null) {
            int installed = 0;
            for (AppEntry a : apps) {
                if (a.installed) installed++;
            }
            tvSuiteSubtitle.setText(installed + " of " + apps.size() + " installed");
        }
        if (tvHomeFooter != null) {
            String ver = "v1.0.0";
            try {
                PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                if (pi.versionName != null && !pi.versionName.isEmpty()) ver = "v" + pi.versionName;
            } catch (Exception ignored) {
            }
            tvHomeFooter.setText(ver + " · " + abi);
        }
    }

    private boolean isDefaultHomeApp(String packageName) {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            android.content.pm.ResolveInfo ri = getPackageManager()
                    .resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            return ri != null && ri.activityInfo != null
                    && packageName.equals(ri.activityInfo.packageName);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isDefaultIme(String imeComponent) {
        try {
            String cur = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            if (cur == null || cur.isEmpty()) return false;
            return cur.equals(imeComponent) || cur.startsWith(imeComponent.split("/")[0] + "/");
        } catch (Exception e) {
            return false;
        }
    }

    private void renderAll() {
        updateSubtitle();
        int pendingCount = 0;
        for (int i = 0; i < apps.size(); i++) {
            AppEntry app = apps.get(i);
            CardViews cv = cardViews.get(i);
            cv.icon.setImageResource(app.iconRes);
            if (cv.iconBox != null) {
                int tileRes = R.drawable.bg_tile_blue;
                if (app.isIme) tileRes = R.drawable.bg_tile_green;
                else if ("Notepad".equalsIgnoreCase(app.name)) tileRes = R.drawable.bg_tile_amber;
                cv.iconBox.setBackgroundResource(tileRes);
            }
            cv.name.setText(app.name);

            String sizeStr = app.getFormattedSize();
            String latestStr = "v" + app.getCleanLatestVersion();
            boolean alreadyApplied = false;

            if (!app.installed) {
                pendingCount++;
                cv.status.setText("Not installed • " + latestStr + (sizeStr.isEmpty() ? "" : " (" + sizeStr + ")"));
                cv.status.setTextColor(Color.parseColor("#8A909E"));
                cv.action.setText("Install");
                cv.action.setBackgroundResource(R.drawable.bg_btn_primary);
                cv.action.setTextColor(Color.parseColor("#090A0C"));
            } else if (app.hasUpdate()) {
                pendingCount++;
                cv.status.setText("v" + app.installedVersion + " → " + latestStr + (sizeStr.isEmpty() ? "" : " (" + sizeStr + ")"));
                cv.status.setTextColor(Color.parseColor("#60A5FA"));
                cv.action.setText("Update");
                cv.action.setBackgroundResource(R.drawable.bg_btn_update);
                cv.action.setTextColor(Color.WHITE);
            } else {
                cv.status.setText("Installed v" + (app.installedVersion != null ? app.installedVersion : app.getCleanLatestVersion()) + " • Up to date");
                cv.status.setTextColor(Color.parseColor("#8A909E"));
                if (app.isIme) {
                    alreadyApplied = isDefaultIme(KBOARD_IME);
                    cv.action.setText(alreadyApplied ? "Applied" : "Apply");
                } else if (app.isLauncher) {
                    alreadyApplied = isDefaultHomeApp(app.packageName);
                    cv.action.setText(alreadyApplied ? "Applied" : (rootAvailable ? "Apply" : "App Info"));
                } else {
                    cv.action.setText("Open");
                }
                if (alreadyApplied) {
                    cv.action.setBackgroundResource(R.drawable.bg_pill_applied);
                    cv.action.setTextColor(Color.parseColor("#2ECC71"));
                } else {
                    cv.action.setBackgroundResource(R.drawable.bg_btn_outline);
                    cv.action.setTextColor(Color.parseColor("#F3F4F6"));
                }
            }

            if (app.busy) {
                cv.action.setEnabled(false);
                cv.action.setAlpha(0.55f);
                cv.progressContainer.setVisibility(View.VISIBLE);
                cv.progressBar.setIndeterminate(app.progress < 0);
                if (app.progress >= 0) {
                    cv.progressBar.setProgress(app.progress);
                }
                cv.progressText.setText(app.progressText != null ? app.progressText : "");
            } else {
                boolean canClick = !batchRunning && !alreadyApplied;
                cv.action.setEnabled(canClick);
                cv.action.setAlpha(batchRunning ? 0.55f : 1f);
                cv.progressContainer.setVisibility(View.GONE);
            }

            View rowView = (View) cv.name.getParent().getParent();
            if (app.isLauncher && app.installed && !app.busy && !batchRunning) {
                final AppEntry launcherEntry = app;
                rowView.setLongClickable(true);
                rowView.setOnLongClickListener(new View.OnLongClickListener() {
                    @Override
                    public boolean onLongClick(View v) {
                        promptForceDisableCompetingLaunchers(launcherEntry);
                        return true;
                    }
                });
            } else {
                rowView.setOnLongClickListener(null);
                rowView.setLongClickable(false);
            }
        }

        btnInstallAll.setEnabled(!batchRunning && pendingCount > 0);
        btnInstallAll.setAlpha(batchRunning ? 0.55f : 1f);
        if (batchRunning) {
            btnInstallAll.setBackgroundResource(R.drawable.bg_btn_secondary);
            btnInstallAll.setTextColor(Color.parseColor("#8A909E"));
            btnInstallAll.setText("Processing...");
        } else if (pendingCount > 0) {
            btnInstallAll.setBackgroundResource(R.drawable.bg_btn_primary);
            btnInstallAll.setTextColor(Color.parseColor("#0B0C0F"));
            btnInstallAll.setText("Install / Update All (" + pendingCount + ")");
        } else {
            btnInstallAll.setBackgroundColor(Color.TRANSPARENT);
            btnInstallAll.setTextColor(Color.parseColor("#2ECC71"));
            btnInstallAll.setText("All Up to Date");
        }
        btnRefresh.setEnabled(!batchRunning);
        btnRefresh.setAlpha(batchRunning ? 0.5f : 1f);
    }

    private void onCardAction(AppEntry app) {
        if (app.busy || batchRunning) return;
        if (app.installed && !app.hasUpdate()) {
            openApp(app);
            return;
        }
        batchRunning = true;
        renderAll();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean ok = downloadAndInstall(app, null);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        batchRunning = false;
                        refreshInstalledStatus();
                        renderAll();
                        if (ok && rootAvailable) {
                            toast(app.name + " installed successfully");
                        }
                    }
                });
            }
        });
    }

    private void installAllPending() {
        final List<AppEntry> queue = new ArrayList<>();
        for (AppEntry app : apps) {
            if (!app.installed || app.hasUpdate()) {
                queue.add(app);
            }
        }
        if (queue.isEmpty()) {
            toast("All apps are up to date");
            return;
        }

        batchRunning = true;
        renderAll();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                int successCount = 0;
                int total = queue.size();
                for (int i = 0; i < total; i++) {
                    AppEntry app = queue.get(i);
                    String prefix = "(" + (i + 1) + "/" + total + ") ";
                    if (downloadAndInstall(app, prefix)) {
                        successCount++;
                    }
                }
                final int finalOk = successCount;
                final int finalTotal = total;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        batchRunning = false;
                        refreshInstalledStatus();
                        renderAll();
                        if (rootAvailable) {
                            toast("Done: " + finalOk + "/" + finalTotal + " installed");
                        }
                    }
                });
            }
        });
    }

    private boolean downloadAndInstall(final AppEntry app, final String prefix) {
        final String p = (prefix != null) ? prefix : "";
        setProgress(app, true, 0, p + "Connecting...");
        File apkFile = new File(ApkFileProvider.getApkDir(this), app.assetName);

        try {
            HttpURLConnection conn = openConnectionWithRedirects(app.downloadUrl);
            int code = conn.getResponseCode();
            if (code != 200) {
                conn.disconnect();
                throw new Exception("HTTP " + code);
            }
            long totalBytes = conn.getContentLength();
            if (totalBytes <= 0 && app.assetSize > 0) {
                totalBytes = app.assetSize;
            }

            try (InputStream is = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(apkFile)) {
                byte[] buf = new byte[16384];
                long downloaded = 0;
                int read;
                int lastPct = -1;
                while ((read = is.read(buf)) != -1) {
                    fos.write(buf, 0, read);
                    downloaded += read;
                    if (totalBytes > 0) {
                        int pct = (int) Math.min(100, (downloaded * 100L) / totalBytes);
                        if (pct != lastPct) {
                            lastPct = pct;
                            setProgress(app, true, pct, p + "Downloading " + pct + "%...");
                        }
                    } else {
                        setProgress(app, true, -1, p + "Downloading " + (downloaded / 1024) + " KB...");
                    }
                }
            }
            conn.disconnect();
        } catch (final Exception e) {
            setProgress(app, false, 0, "");
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    toast("Failed to download " + app.name + ": " + e.getMessage());
                }
            });
            return false;
        }

        if (rootAvailable) {
            setProgress(app, true, -1, p + "Installing (root)...");
            final RootInstaller.InstallResult res = RootInstaller.installSilent(apkFile);
            if (res.success) {
                apkFile.delete();
                setProgress(app, false, 100, "");
                return true;
            }
            // Fallback to manual installer if root install failed
            setProgress(app, false, 0, "");
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    toast("Root install failed (" + app.name + "), opening installer...");
                    launchManualInstaller(apkFile);
                }
            });
            return false;
        } else {
            setProgress(app, false, 0, "");
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    launchManualInstaller(apkFile);
                }
            });
            return true;
        }
    }

    private void launchManualInstaller(File apkFile) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !getPackageManager().canRequestPackageInstalls()) {
            toast("Allow \"Install unknown apps\" and try again");
            Intent permIntent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName()));
            try {
                startActivity(permIntent);
            } catch (Exception ignored) {
            }
            return;
        }
        try {
            Uri uri = ApkFileProvider.getUriForFile(apkFile);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (Exception e) {
            toast("Failed to open installer: " + e.getMessage());
        }
    }

    private void openApp(AppEntry app) {
        try {
            if (app.isIme) {
                applyKeyboard(app);
                return;
            }
            if (app.isLauncher) {
                if (rootAvailable) {
                    applyLauncher(app);
                } else {
                    openAppInfo(app, "Open Home app setting to set " + app.name);
                }
                return;
            }
            Intent launch = getPackageManager().getLaunchIntentForPackage(app.packageName);
            if (launch != null) {
                startActivity(launch);
            } else {
                toast("No launch activity for " + app.name);
            }
        } catch (Exception e) {
            toast("Failed to open " + app.name);
        }
    }

    private void openAppInfo(AppEntry app, String tipMessage) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + app.packageName));
            startActivity(i);
            if (tipMessage != null && !tipMessage.isEmpty()) {
                toast(tipMessage);
            }
        } catch (Exception e) {
            toast("Cannot open App Info");
        }
    }

    private void applyLauncher(final AppEntry app) {
        if (RootInstaller.isRootSkipped(this) || (!rootAvailable && !RootInstaller.hasSuBinary())) {
            openAppInfo(app, "Root required, opening App Info");
            return;
        }
        setProgress(app, true, -1, "Applying...");
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean useRoot = rootAvailable || RootInstaller.checkRootIfAllowed(MainActivity.this);
                rootAvailable = useRoot;
                if (!useRoot) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            setProgress(app, false, 0, "");
                            renderAll();
                            openAppInfo(app, "Root required, opening App Info");
                        }
                    });
                    return;
                }

                final List<String> competing = getCompetingHomeComponents(app.packageName);
                RootInstaller.InstallResult lastRes = applyHomeRoleAndActivity(app.packageName, competing);
                final boolean nowDefault = isDefaultHomeApp(app.packageName);
                final boolean ok = nowDefault || isHomeCommandSuccess(lastRes);
                final RootInstaller.InstallResult finalRes = lastRes;

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setProgress(app, false, 0, "");
                        renderAll();
                        if (nowDefault) {
                            toast("Default launcher applied");
                        } else if (!competing.isEmpty()) {
                            showForceDisableLaunchersDialog(app, competing);
                        } else if (ok) {
                            toast("Default launcher applied");
                        } else {
                            toast("Failed (" + finalRes.message + ")");
                        }
                    }
                });
            }
        });
    }

    private List<String> getCompetingHomeComponents(String targetPkg) {
        java.util.Set<String> found = new java.util.LinkedHashSet<>();
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            PackageManager pm = getPackageManager();
            int flags = (Build.VERSION.SDK_INT >= 23) ? PackageManager.MATCH_ALL : 0;
            List<android.content.pm.ResolveInfo> list = pm.queryIntentActivities(home, flags);
            if (list != null) {
                for (android.content.pm.ResolveInfo ri : list) {
                    if (ri == null || ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    String cls = ri.activityInfo.name;
                    if (pkg == null || cls == null || pkg.isEmpty() || cls.isEmpty() || pkg.equals(targetPkg)) continue;
                    if ("android".equals(pkg)
                            || "com.android.settings".equals(pkg)
                            || "com.android.fallback".equals(pkg)) {
                        continue;
                    }
                    try {
                        android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                        if (ai == null || !ai.enabled) continue;
                        android.content.ComponentName cn = new android.content.ComponentName(pkg, cls);
                        int compState = pm.getComponentEnabledSetting(cn);
                        if (compState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                                || compState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER) {
                            continue;
                        }
                        found.add(pkg + "/" + cls);
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return new ArrayList<>(found);
    }

    private RootInstaller.InstallResult applyHomeRoleAndActivity(String targetPkg, List<String> competingComponents) {
        java.util.Set<String> pkgs = new java.util.LinkedHashSet<>();
        for (String comp : competingComponents) {
            int slash = comp.indexOf('/');
            pkgs.add(slash > 0 ? comp.substring(0, slash) : comp);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            for (String other : pkgs) {
                String safeOther = other.replace("'", "'\\''");
                RootInstaller.runShell("cmd role remove-role-holder --user 0 android.app.role.HOME '" + safeOther + "'");
                RootInstaller.runShell("cmd package clear-package-preferred-activities '" + safeOther + "'");
            }
            RootInstaller.runShell("cmd role add-role-holder --user 0 android.app.role.HOME '" + targetPkg + "'");
        } else {
            for (String other : pkgs) {
                String safeOther = other.replace("'", "'\\''");
                RootInstaller.runShell("cmd package clear-package-preferred-activities '" + safeOther + "'");
            }
        }
        RootInstaller.InstallResult res = RootInstaller.runShell(
                "cmd package set-home-activity --user 0 " + LAUNCHER_COMPONENT
        );
        if (!isHomeCommandSuccess(res)) {
            res = RootInstaller.runShell("cmd package set-home-activity " + LAUNCHER_COMPONENT);
        }
        if (!isHomeCommandSuccess(res)) {
            res = RootInstaller.runShell("pm set-home-activity " + LAUNCHER_COMPONENT);
        }
        return res;
    }

    private void promptForceDisableCompetingLaunchers(final AppEntry app) {
        if (RootInstaller.isRootSkipped(this) || (!rootAvailable && !RootInstaller.hasSuBinary())) {
            toast("Root required to override competing launchers");
            return;
        }
        List<String> competing = getCompetingHomeComponents(app.packageName);
        if (competing.isEmpty()) {
            toast("No competing Home activities enabled");
            return;
        }
        showForceDisableLaunchersDialog(app, competing);
    }

    private void showForceDisableLaunchersDialog(final AppEntry app, final List<String> competingComponents) {
        PackageManager pm = getPackageManager();
        StringBuilder sb = new StringBuilder();
        sb.append("Competing Home activity detected:\n");
        for (String comp : competingComponents) {
            int slash = comp.indexOf('/');
            String pkg = slash > 0 ? comp.substring(0, slash) : comp;
            String label = pkg;
            try {
                CharSequence cs = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
                if (cs != null && cs.length() > 0) label = cs.toString();
            } catch (Exception ignored) {
            }
            sb.append("• ").append(label).append("\n  ").append(comp).append("\n");
        }
        sb.append("\nDisable only the Home activity above so pressing Home always opens Launcher?\n\n");
        sb.append("The launcher package itself stays enabled, so Recent Apps keeps working.");

        new AlertDialog.Builder(this)
                .setTitle("Force Default Launcher")
                .setMessage(sb.toString())
                .setPositiveButton("Force Override", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        forceDisableCompetingLaunchers(app, competingComponents);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void forceDisableCompetingLaunchers(final AppEntry app, final List<String> competingComponents) {
        setProgress(app, true, -1, "Overriding Home...");
        executor.execute(new Runnable() {
            @Override
            public void run() {
                boolean useRoot = rootAvailable || RootInstaller.checkRootIfAllowed(MainActivity.this);
                rootAvailable = useRoot;
                if (!useRoot) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            setProgress(app, false, 0, "");
                            renderAll();
                            toast("Root required");
                        }
                    });
                    return;
                }
                int disabled = 0;
                for (String comp : competingComponents) {
                    String safeComp = comp.replace("'", "'\\''");
                    RootInstaller.InstallResult res = RootInstaller.runShell("pm disable '" + safeComp + "'");
                    if (!res.success) {
                        res = RootInstaller.runShell("pm disable-user --user 0 '" + safeComp + "'");
                    }
                    if (res.success) {
                        disabled++;
                    }
                }
                applyHomeRoleAndActivity(app.packageName, competingComponents);
                final int finalDisabled = disabled;
                final int total = competingComponents.size();
                final boolean nowDefault = isDefaultHomeApp(app.packageName);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setProgress(app, false, 0, "");
                        renderAll();
                        if (finalDisabled == total && nowDefault) {
                            toast("Forced Home (Recent Apps kept active)");
                        } else if (finalDisabled > 0) {
                            toast("Disabled " + finalDisabled + "/" + total + " Home activity");
                        } else {
                            toast("ROM blocked disabling competing Home activity");
                        }
                    }
                });
            }
        });
    }

    private static boolean isHomeCommandSuccess(RootInstaller.InstallResult res) {
        if (res == null || !res.success) return false;
        String msg = res.message != null ? res.message.toLowerCase(java.util.Locale.US) : "";
        return !msg.contains("error") && !msg.contains("failure") && !msg.contains("exception") && !msg.contains("unknown command");
    }

    private void applyKeyboard(final AppEntry app) {
        if (RootInstaller.isRootSkipped(this) || (!rootAvailable && !RootInstaller.hasSuBinary())) {
            toast("Root required, opening keyboard settings");
            try {
                startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
            } catch (Exception ignored) {
            }
            return;
        }
        setProgress(app, true, -1, "Applying...");
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final boolean useRoot = rootAvailable || RootInstaller.checkRootIfAllowed(MainActivity.this);
                rootAvailable = useRoot;
                if (!useRoot) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            setProgress(app, false, 0, "");
                            updateSubtitle();
                            toast("Root required, opening keyboard settings");
                            try {
                                startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
                            } catch (Exception ignored) {
                            }
                        }
                    });
                    return;
                }

                final RootInstaller.InstallResult imeRes = RootInstaller.runShell(
                        "ime enable " + KBOARD_IME + " && ime set " + KBOARD_IME
                );
                if (imeRes.success) {
                    RootInstaller.InstallResult disRes = RootInstaller.runShell(
                            "pm disable-user --user 0 " + GBOARD_PKG
                    );
                    if (!disRes.success) {
                        disRes = RootInstaller.runShell("pm disable " + GBOARD_PKG);
                    }
                    if (disRes.success) {
                        RootInstaller.markDisabledByToolbox(MainActivity.this, GBOARD_PKG);
                    }
                    RootInstaller.runShell("am force-stop " + GBOARD_PKG);
                }

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setProgress(app, false, 0, "");
                        updateSubtitle();
                        if (imeRes.success) {
                            toast("Keyboard applied");
                            renderAll();
                        } else {
                            toast("Failed (" + imeRes.message + ")");
                        }
                    }
                });
            }
        });
    }

    private void setProgress(final AppEntry app, final boolean busy, final int progress, final String text) {
        app.busy = busy;
        app.progress = progress;
        app.progressText = text;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                renderAll();
            }
        });
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private static HttpURLConnection openConnection(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        return conn;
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

    private static HttpURLConnection openConnectionWithRedirects(String urlStr) throws Exception {
        String current = urlStr;
        for (int i = 0; i < 6; i++) {
            URL target = new URL(current);
            if (!isAllowedDownloadUrl(target)) {
                throw new Exception("Blocked untrusted download URL");
            }
            HttpURLConnection conn = (HttpURLConnection) target.openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new Exception("Empty redirect");
                }
                current = new URL(target, loc).toString();
                continue;
            }
            return conn;
        }
        throw new Exception("Too many redirects");
    }

    private static String readStream(InputStream is) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString();
    }
}
