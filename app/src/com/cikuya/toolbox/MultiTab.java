package com.cikuya.toolbox;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Controller for the dedicated Multi-Window tab (Bottom Nav #2).
 * Uses a 1-column list in portrait and a 2-column grid in landscape.
 * Omits USER/GAME badges and uses squircle buttons matching the Home tab.
 */
final class MultiTab {
    interface RootProvider {
        boolean isRootAvailable();
        void setRootAvailable(boolean available);
        void goToHome();
    }

    private static final String LAUNCHER_PKG = "com.cikuya.launcher";
    private static final String PREFS_MULTI = "multi_prefs";
    private static final String KEY_HIDE_OPEN_TIP = "hide_open_first_tip";

    private static final class MultiItem {
        final String packageName;
        final String label;

        MultiItem(String packageName, String label) {
            this.packageName = packageName;
            this.label = label;
        }
    }

    private final Activity activity;
    private final RootProvider rootProvider;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService iconExecutor = Executors.newFixedThreadPool(2);

    private final List<MultiItem> items = new ArrayList<>();
    private final Set<String> selectedPkgs = new HashSet<>();
    private final Set<String> savedFloatingPkgs = new HashSet<>();
    private final Map<String, Drawable> iconCache = new HashMap<>();

    private final TextView tvSubtitle;
    private final Button btnDisableAll;
    private final Button btnEnableAll;
    private final LinearLayout gridContainer;
    private final TextView tvEmpty;

    MultiTab(Activity activity, View root, RootProvider rootProvider) {
        this.activity = activity;
        this.rootProvider = rootProvider;

        tvSubtitle = root.findViewById(R.id.tv_multi_subtitle);
        btnDisableAll = root.findViewById(R.id.btn_multi_disable_all);
        btnEnableAll = root.findViewById(R.id.btn_multi_enable_all);
        gridContainer = root.findViewById(R.id.multi_grid_container);
        tvEmpty = root.findViewById(R.id.tv_multi_empty);

        savedFloatingPkgs.clear();
        savedFloatingPkgs.addAll(FreeformHelper.getSavedFloatingPackages(activity));

        btnDisableAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                disableAll();
            }
        });
        btnEnableAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enableAll();
            }
        });

        refresh();
    }

    void refresh() {
        savedFloatingPkgs.clear();
        savedFloatingPkgs.addAll(FreeformHelper.getSavedFloatingPackages(activity));

        executor.execute(new Runnable() {
            @Override
            public void run() {
                PackageManager pm = activity.getPackageManager();
                String selfPkg = activity.getPackageName();
                List<ApplicationInfo> installed = pm.getInstalledApplications(0);
                final List<MultiItem> loaded = new ArrayList<>();
                final Set<String> validPkgs = new HashSet<>();

                for (ApplicationInfo ai : installed) {
                    if (ai == null || ai.packageName == null) continue;
                    if (!ai.enabled || ai.packageName.equals(selfPkg)) continue;
                    boolean isGame = (Build.VERSION.SDK_INT >= 26 && ai.category == ApplicationInfo.CATEGORY_GAME)
                            || (ai.flags & ApplicationInfo.FLAG_IS_GAME) != 0;
                    boolean isSocial = (Build.VERSION.SDK_INT >= 26 && ai.category == ApplicationInfo.CATEGORY_SOCIAL);
                    if (!isGame && !isSocial) continue;
                    if (pm.getLaunchIntentForPackage(ai.packageName) == null) continue;

                    String label;
                    try {
                        CharSequence cs = pm.getApplicationLabel(ai);
                        label = (cs != null && cs.length() > 0) ? cs.toString() : ai.packageName;
                    } catch (Exception e) {
                        label = ai.packageName;
                    }
                    loaded.add(new MultiItem(ai.packageName, label));
                    validPkgs.add(ai.packageName);
                }

                Collections.sort(loaded, new Comparator<MultiItem>() {
                    @Override
                    public int compare(MultiItem a, MultiItem b) {
                        int c = a.label.compareToIgnoreCase(b.label);
                        return (c != 0) ? c : a.packageName.compareToIgnoreCase(b.packageName);
                    }
                });

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        items.clear();
                        items.addAll(loaded);
                        selectedPkgs.retainAll(validPkgs);
                        savedFloatingPkgs.retainAll(validPkgs);
                        renderGrid();
                    }
                });
            }
        });
    }

    void onOrientationChanged() {
        renderGrid();
    }

    void destroy() {
        executor.shutdownNow();
        iconExecutor.shutdownNow();
    }

    private void updateHeader() {
        int enabledCount = savedFloatingPkgs.size();
        int selCount = selectedPkgs.size();
        String sub = enabledCount + " enabled • Auto Cascade";
        if (selCount > 0) {
            sub = selCount + " selected • " + enabledCount + " enabled";
        }
        tvSubtitle.setText(sub);

        boolean canEnableAll = selCount > 0 || (!items.isEmpty() && enabledCount < items.size());
        boolean canDisableAll = enabledCount > 0;

        btnEnableAll.setText(selCount > 0 ? ("Enable (" + selCount + ")") : "Enable All");
        btnEnableAll.setEnabled(canEnableAll);
        btnEnableAll.setAlpha(canEnableAll ? 1f : 0.45f);

        btnDisableAll.setEnabled(canDisableAll);
        btnDisableAll.setAlpha(canDisableAll ? 1f : 0.45f);
    }

    private void renderGrid() {
        updateHeader();
        gridContainer.removeAllViews();
        if (items.isEmpty()) {
            tvEmpty.setVisibility(View.VISIBLE);
            return;
        }
        tvEmpty.setVisibility(View.GONE);

        boolean landscape = activity.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        int cols = landscape ? 2 : 1;
        float d = activity.getResources().getDisplayMetrics().density;
        int gap = (int) (8 * d);
        LayoutInflater inflater = LayoutInflater.from(activity);

        for (int i = 0; i < items.size(); i += cols) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rlp.topMargin = gap;
            row.setLayoutParams(rlp);

            for (int c = 0; c < cols; c++) {
                int idx = i + c;
                if (idx < items.size()) {
                    View card = buildCard(inflater, items.get(idx));
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    if (c > 0) clp.leftMargin = gap;
                    row.addView(card, clp);
                } else {
                    View spacer = new View(activity);
                    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    if (c > 0) slp.leftMargin = gap;
                    row.addView(spacer, slp);
                }
            }
            gridContainer.addView(row);
        }
    }

    private View buildCard(LayoutInflater inflater, final MultiItem item) {
        View card = inflater.inflate(R.layout.item_multi_app, gridContainer, false);
        View info = card.findViewById(R.id.layout_multi_info);
        final CheckBox cb = card.findViewById(R.id.cb_multi_item);
        final ImageView iv = card.findViewById(R.id.iv_multi_icon);
        TextView tvName = card.findViewById(R.id.tv_multi_name);
        TextView tvPkg = card.findViewById(R.id.tv_multi_pkg);
        Button btnPrimary = card.findViewById(R.id.btn_multi_primary);
        Button btnDisable = card.findViewById(R.id.btn_multi_disable);

        if (Build.VERSION.SDK_INT >= 21) {
            cb.setButtonTintList(ColorStateList.valueOf(Color.parseColor("#30D158")));
        }
        cb.setChecked(selectedPkgs.contains(item.packageName));
        tvName.setText(item.label);
        tvPkg.setText(item.packageName);

        info.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (selectedPkgs.contains(item.packageName)) {
                    selectedPkgs.remove(item.packageName);
                } else {
                    selectedPkgs.add(item.packageName);
                }
                cb.setChecked(selectedPkgs.contains(item.packageName));
                updateHeader();
            }
        });

        boolean isEnabled = savedFloatingPkgs.contains(item.packageName);
        if (isEnabled) {
            btnPrimary.setText("Open");
            btnPrimary.setBackgroundResource(R.drawable.bg_btn_primary);
            btnPrimary.setTextColor(Color.parseColor("#090A0C"));
            btnPrimary.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    launchSingle(item, FreeformHelper.SLOT_CASCADE);
                }
            });
            btnPrimary.setLongClickable(true);
            btnPrimary.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    Toast.makeText(activity, "Opening " + item.label + " fullscreen", Toast.LENGTH_SHORT).show();
                    launchSingle(item, FreeformHelper.SLOT_FULLSCREEN);
                    return true;
                }
            });
        } else {
            btnPrimary.setText("Enable");
            btnPrimary.setBackgroundResource(R.drawable.bg_btn_enable);
            btnPrimary.setTextColor(Color.parseColor("#30D158"));
            btnPrimary.setOnLongClickListener(null);
            btnPrimary.setLongClickable(false);
            btnPrimary.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    setEnabled(item.packageName, true);
                }
            });
        }

        btnDisable.setEnabled(isEnabled);
        btnDisable.setAlpha(isEnabled ? 1f : 0.35f);
        btnDisable.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setEnabled(item.packageName, false);
            }
        });

        Drawable cached = iconCache.get(item.packageName);
        if (cached != null) {
            iv.setImageDrawable(cached);
        } else {
            iv.setImageResource(R.drawable.ic_nav_apps);
            iv.setTag(item.packageName);
            iconExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        final Drawable d = activity.getPackageManager().getApplicationIcon(item.packageName);
                        iconCache.put(item.packageName, d);
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (item.packageName.equals(iv.getTag())) {
                                    iv.setImageDrawable(d);
                                }
                            }
                        });
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        return card;
    }

    private boolean isLauncherInstalled() {
        try {
            activity.getPackageManager().getPackageInfo(LAUNCHER_PKG, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void showLauncherRequiredDialog() {
        new android.app.AlertDialog.Builder(activity)
                .setTitle("Launcher Required")
                .setMessage("Install Launcher from Suite Apps on the Home tab to enable Multi-Window.")
                .setPositiveButton("Go to Home", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        rootProvider.goToHome();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showOpenFirstTipDialog(final Runnable onConfirm, final Runnable onCancel) {
        final android.content.SharedPreferences sp = activity.getSharedPreferences(PREFS_MULTI, android.content.Context.MODE_PRIVATE);
        float d = activity.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int ph = (int) (24 * d);
        int pt = (int) (8 * d);
        box.setPadding(0, pt, 0, 0);

        TextView tvMsg = new TextView(activity);
        tvMsg.setText("Open the app once in normal mode and keep it in Recents before using Multi-Window.");
        tvMsg.setTextColor(Color.parseColor("#F3F4F6"));
        tvMsg.setTextSize(13f);
        tvMsg.setLineSpacing(2f * d, 1f);
        tvMsg.setPadding(ph, 0, ph, 0);
        box.addView(tvMsg);

        final CheckBox cbDontShow = new CheckBox(activity);
        cbDontShow.setText("Don't show again");
        cbDontShow.setTextColor(Color.parseColor("#F5F6F8"));
        cbDontShow.setTextSize(13f);
        if (Build.VERSION.SDK_INT >= 21) {
            cbDontShow.setButtonTintList(ColorStateList.valueOf(Color.parseColor("#30D158")));
        }
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = (int) (18 * d);
        clp.rightMargin = ph;
        clp.topMargin = (int) (6 * d);
        box.addView(cbDontShow, clp);

        android.text.SpannableString title = new android.text.SpannableString("Required: Open App First");
        title.setSpan(new android.text.style.ForegroundColorSpan(Color.parseColor("#EF4444")),
                0, title.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        new android.app.AlertDialog.Builder(activity)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("Enable", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        if (cbDontShow.isChecked()) {
                            sp.edit().putBoolean(KEY_HIDE_OPEN_TIP, true).apply();
                        }
                        onConfirm.run();
                    }
                })
                .setNegativeButton("Cancel", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        if (onCancel != null) onCancel.run();
                    }
                })
                .setOnCancelListener(new android.content.DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(android.content.DialogInterface dialog) {
                        if (onCancel != null) onCancel.run();
                    }
                })
                .show();
    }

    private void setEnabled(final String pkg, final boolean enable) {
        if (enable && !isLauncherInstalled()) {
            showLauncherRequiredDialog();
            return;
        }
        if (enable) {
            boolean hideTip = activity.getSharedPreferences(PREFS_MULTI, android.content.Context.MODE_PRIVATE)
                    .getBoolean(KEY_HIDE_OPEN_TIP, false);
            if (!hideTip) {
                showOpenFirstTipDialog(new Runnable() {
                    @Override
                    public void run() {
                        applyEnabledState(pkg, true);
                    }
                }, null);
                return;
            }
        }
        applyEnabledState(pkg, enable);
    }

    private void applyEnabledState(final String pkg, final boolean enable) {
        if (enable) {
            savedFloatingPkgs.add(pkg);
            FreeformHelper.setPackageFloatingSaved(activity, pkg, true);
        } else {
            savedFloatingPkgs.remove(pkg);
            FreeformHelper.setPackageFloatingSaved(activity, pkg, false);
        }
        renderGrid();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                boolean useRoot = rootProvider.isRootAvailable() || RootInstaller.checkRootIfAllowed(activity);
                rootProvider.setRootAvailable(useRoot);
                FreeformHelper.syncSavedFloatingToGlobal(activity, useRoot);
                if (!enable && useRoot) {
                    FreeformHelper.removeFreeformStacksForPackage(pkg);
                }
            }
        });
    }

    private void launchSingle(final MultiItem item, final int slot) {
        activity.moveTaskToBack(true);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(150);
                } catch (InterruptedException ignored) {
                }
                boolean useRoot = rootProvider.isRootAvailable() || RootInstaller.checkRootIfAllowed(activity);
                rootProvider.setRootAvailable(useRoot);
                if (slot != FreeformHelper.SLOT_FULLSCREEN) {
                    FreeformHelper.syncSavedFloatingToGlobal(activity, useRoot);
                }
                final FreeformHelper.Result res = FreeformHelper.launch(
                        activity, item.packageName, slot, useRoot);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!res.success) {
                            Toast.makeText(activity, "Failed: " + res.message, Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        });
    }

    private void enableAll() {
        if (items.isEmpty()) return;
        if (!isLauncherInstalled()) {
            showLauncherRequiredDialog();
            return;
        }
        boolean hideTip = activity.getSharedPreferences(PREFS_MULTI, android.content.Context.MODE_PRIVATE)
                .getBoolean(KEY_HIDE_OPEN_TIP, false);
        if (!hideTip) {
            showOpenFirstTipDialog(new Runnable() {
                @Override
                public void run() {
                    applyEnableAll();
                }
            }, new Runnable() {
                @Override
                public void run() {
                    selectedPkgs.clear();
                    renderGrid();
                }
            });
            return;
        }
        applyEnableAll();
    }

    private void applyEnableAll() {
        final boolean onlySelected = !selectedPkgs.isEmpty();
        final Set<String> targets = new HashSet<>(selectedPkgs);
        int enabledNow = 0;
        for (MultiItem it : items) {
            if (onlySelected && !targets.contains(it.packageName)) continue;
            if (!savedFloatingPkgs.contains(it.packageName)) {
                savedFloatingPkgs.add(it.packageName);
                FreeformHelper.setPackageFloatingSaved(activity, it.packageName, true);
            }
            enabledNow++;
        }
        selectedPkgs.clear();
        final int total = enabledNow;
        renderGrid();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                boolean useRoot = rootProvider.isRootAvailable() || RootInstaller.checkRootIfAllowed(activity);
                rootProvider.setRootAvailable(useRoot);
                FreeformHelper.syncSavedFloatingToGlobal(activity, useRoot);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(activity,
                                "Enabled Multi-Window for " + total + (total == 1 ? " app" : " apps"),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void disableAll() {
        final boolean hadSaved = !savedFloatingPkgs.isEmpty();
        selectedPkgs.clear();
        savedFloatingPkgs.clear();
        FreeformHelper.clearAllSavedFloatingPackages(activity);
        renderGrid();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                boolean useRoot = rootProvider.isRootAvailable() || RootInstaller.checkRootIfAllowed(activity);
                rootProvider.setRootAvailable(useRoot);
                FreeformHelper.syncSavedFloatingToGlobal(activity, useRoot);
                final int count = useRoot ? FreeformHelper.resetAllFreeformTasks(activity, true) : 0;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        String msg = count > 0
                                ? ("Disabled all & closed " + count + (count == 1 ? " window" : " windows"))
                                : (hadSaved ? "Disabled Multi-Window for all apps" : "No floating windows open");
                        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }
}
