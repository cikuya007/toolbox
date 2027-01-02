package com.cikuya.toolbox;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Controller for the Display tab:
 * Side-by-side Display & Rotation cards (in landscape) and 2-column Bento Device Info specs.
 */
final class DisplayTab {
    interface Host {
        boolean isRootAvailable();
        void applyDisplay(DisplayHelper.DisplayState prev, int preset,
                          int customW, int customH, int customDpi,
                          int rotationMode, Button triggerButton);
    }

    private static final int PRESET_DEFAULT = DisplayConstants.PRESET_DEFAULT;
    private static final int PRESET_FHD = DisplayConstants.PRESET_FHD;
    private static final int PRESET_2K = DisplayConstants.PRESET_2K;
    private static final int PRESET_CUSTOM = DisplayConstants.PRESET_CUSTOM;
    private static final int PRESET_4K = DisplayConstants.PRESET_4K;
    private static final int FHD_WIDTH = DisplayConstants.FHD_WIDTH;
    private static final int FHD_HEIGHT = DisplayConstants.FHD_HEIGHT;
    private static final int FHD_DPI = DisplayConstants.FHD_DPI;
    private static final int QHD_WIDTH = DisplayConstants.QHD_WIDTH;
    private static final int QHD_HEIGHT = DisplayConstants.QHD_HEIGHT;
    private static final int QHD_DPI = DisplayConstants.QHD_DPI;
    private static final int UHD_WIDTH = DisplayConstants.UHD_WIDTH;
    private static final int UHD_HEIGHT = DisplayConstants.UHD_HEIGHT;
    private static final int UHD_DPI = DisplayConstants.UHD_DPI;

    private final Activity activity;
    private final Host host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private final LinearLayout controlsRow;
    private final LinearLayout cardResolution;
    private final LinearLayout cardOrientation;
    private final LinearLayout infoGrid;
    private final LinearLayout infoColLeft;
    private final LinearLayout infoColRight;

    private final TextView tvDisplayCurrent;
    private final Button[] presetButtons;
    private final View layoutCustom;
    private final EditText etWidth;
    private final EditText etHeight;
    private final EditText etDpi;
    private final Button[] rotButtons;
    private final Button btnApply;
    private final Button btnCopyInfo;
    private final Button btnRefreshInfo;

    private int selectedPreset = PRESET_DEFAULT;
    private int selectedRotation = DisplayHelper.ROTATION_AUTO;
    private DisplayHelper.DisplayState currentState;
    private DeviceInfoHelper.Report lastReport;
    private String lastPlainSpecs = "";

    DisplayTab(Activity activity, View root, Host host) {
        this.activity = activity;
        this.host = host;

        controlsRow = root.findViewById(R.id.display_controls_row);
        cardResolution = root.findViewById(R.id.card_resolution);
        cardOrientation = root.findViewById(R.id.card_orientation);
        infoGrid = root.findViewById(R.id.device_info_grid);
        infoColLeft = root.findViewById(R.id.device_info_col_left);
        infoColRight = root.findViewById(R.id.device_info_col_right);

        tvDisplayCurrent = root.findViewById(R.id.tv_tools_display_current);
        Button btnDef = root.findViewById(R.id.btn_t_preset_default);
        Button btnFhd = root.findViewById(R.id.btn_t_preset_fhd);
        Button btn2k = root.findViewById(R.id.btn_t_preset_2k);
        Button btn4k = root.findViewById(R.id.btn_t_preset_4k);
        Button btnCust = root.findViewById(R.id.btn_t_preset_custom);
        presetButtons = new Button[]{btnDef, btnFhd, btn2k, btnCust, btn4k};

        layoutCustom = root.findViewById(R.id.layout_t_custom);
        etWidth = root.findViewById(R.id.et_t_width);
        etHeight = root.findViewById(R.id.et_t_height);
        etDpi = root.findViewById(R.id.et_t_dpi);

        Button btnAuto = root.findViewById(R.id.btn_t_rot_auto);
        Button btnLand = root.findViewById(R.id.btn_t_rot_land);
        Button btnPort = root.findViewById(R.id.btn_t_rot_port);
        rotButtons = new Button[]{btnAuto, btnLand, btnPort};

        btnApply = root.findViewById(R.id.btn_t_apply_display);
        btnCopyInfo = root.findViewById(R.id.btn_t_info_copy);
        btnRefreshInfo = root.findViewById(R.id.btn_t_info_refresh);

        final int[] presetValues = {PRESET_DEFAULT, PRESET_FHD, PRESET_2K, PRESET_CUSTOM, PRESET_4K};
        for (int i = 0; i < presetButtons.length; i++) {
            final int preset = presetValues[i];
            presetButtons[i].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectedPreset = preset;
                    updateSelectionStyles();
                    if (preset != PRESET_CUSTOM) {
                        DisplayHelper.DisplayState prev = (currentState != null)
                                ? currentState : DisplayHelper.getCurrentDisplay(DisplayTab.this.activity);
                        DisplayTab.this.host.applyDisplay(prev, preset, 0, 0, 0, selectedRotation, btnApply);
                    }
                }
            });
        }

        final int[] rotModes = {DisplayHelper.ROTATION_AUTO, DisplayHelper.ROTATION_LANDSCAPE, DisplayHelper.ROTATION_PORTRAIT};
        for (int i = 0; i < rotButtons.length; i++) {
            final int mode = rotModes[i];
            rotButtons[i].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectedRotation = mode;
                    updateSelectionStyles();
                    int applyPreset = (selectedPreset == PRESET_CUSTOM) ? PRESET_DEFAULT : selectedPreset;
                    DisplayHelper.DisplayState prev = (currentState != null)
                            ? currentState : DisplayHelper.getCurrentDisplay(DisplayTab.this.activity);
                    if (selectedPreset == PRESET_CUSTOM) {
                        DisplayTab.this.host.applyDisplay(prev, PRESET_CUSTOM,
                                prev.portraitWidth, prev.portraitHeight, prev.dpi, selectedRotation, btnApply);
                    } else {
                        DisplayTab.this.host.applyDisplay(prev, applyPreset, 0, 0, 0, selectedRotation, btnApply);
                    }
                }
            });
        }

        btnApply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cw = 0, ch = 0, cd = 0;
                if (selectedPreset == PRESET_CUSTOM) {
                    try {
                        cw = Integer.parseInt(etWidth.getText().toString().trim());
                        ch = Integer.parseInt(etHeight.getText().toString().trim());
                        cd = Integer.parseInt(etDpi.getText().toString().trim());
                    } catch (NumberFormatException e) {
                        Toast.makeText(DisplayTab.this.activity, "Enter valid numbers", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (cw < 240 || ch < 240 || cw > 4096 || ch > 4096 || cd < 80 || cd > 960) {
                        Toast.makeText(DisplayTab.this.activity, "Value out of safe range", Toast.LENGTH_SHORT).show();
                        return;
                    }
                }
                btnApply.setEnabled(false);
                DisplayHelper.DisplayState prev = (currentState != null)
                        ? currentState : DisplayHelper.getCurrentDisplay(DisplayTab.this.activity);
                DisplayTab.this.host.applyDisplay(prev, selectedPreset, cw, ch, cd, selectedRotation, btnApply);
            }
        });

        btnCopyInfo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (lastPlainSpecs.isEmpty()) return;
                ClipboardManager cm = (ClipboardManager) DisplayTab.this.activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Device Info", lastPlainSpecs));
                    Toast.makeText(DisplayTab.this.activity, "Device info copied", Toast.LENGTH_SHORT).show();
                }
            }
        });

        btnRefreshInfo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshDeviceInfo();
            }
        });

        onOrientationChanged();
        refresh();
    }

    private boolean isWideLandscape() {
        Configuration cfg = activity.getResources().getConfiguration();
        return cfg.orientation == Configuration.ORIENTATION_LANDSCAPE && cfg.screenWidthDp >= 640;
    }

    void onOrientationChanged() {
        boolean wide = isWideLandscape();
        float d = activity.getResources().getDisplayMetrics().density;
        int gap = (int) (10 * d);

        if (controlsRow != null && cardResolution != null && cardOrientation != null) {
            if (wide) {
                controlsRow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams lp1 = (LinearLayout.LayoutParams) cardResolution.getLayoutParams();
                lp1.width = 0;
                lp1.weight = 1.25f;
                lp1.rightMargin = gap / 2;
                cardResolution.setLayoutParams(lp1);
                LinearLayout.LayoutParams lp2 = (LinearLayout.LayoutParams) cardOrientation.getLayoutParams();
                lp2.width = 0;
                lp2.weight = 1f;
                lp2.topMargin = 0;
                lp2.leftMargin = gap / 2;
                cardOrientation.setLayoutParams(lp2);
            } else {
                controlsRow.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams lp1 = (LinearLayout.LayoutParams) cardResolution.getLayoutParams();
                lp1.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp1.weight = 0f;
                lp1.rightMargin = 0;
                cardResolution.setLayoutParams(lp1);
                LinearLayout.LayoutParams lp2 = (LinearLayout.LayoutParams) cardOrientation.getLayoutParams();
                lp2.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp2.weight = 0f;
                lp2.topMargin = gap;
                lp2.leftMargin = 0;
                cardOrientation.setLayoutParams(lp2);
            }
        }

        if (infoGrid != null && infoColLeft != null && infoColRight != null) {
            if (wide) {
                infoGrid.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams lpL = (LinearLayout.LayoutParams) infoColLeft.getLayoutParams();
                lpL.width = 0;
                lpL.weight = 1f;
                lpL.rightMargin = gap / 2;
                infoColLeft.setLayoutParams(lpL);
                LinearLayout.LayoutParams lpR = (LinearLayout.LayoutParams) infoColRight.getLayoutParams();
                lpR.width = 0;
                lpR.weight = 1f;
                lpR.leftMargin = gap / 2;
                lpR.topMargin = 0;
                infoColRight.setLayoutParams(lpR);
            } else {
                infoGrid.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams lpL = (LinearLayout.LayoutParams) infoColLeft.getLayoutParams();
                lpL.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lpL.weight = 0f;
                lpL.rightMargin = 0;
                infoColLeft.setLayoutParams(lpL);
                LinearLayout.LayoutParams lpR = (LinearLayout.LayoutParams) infoColRight.getLayoutParams();
                lpR.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lpR.weight = 0f;
                lpR.leftMargin = 0;
                lpR.topMargin = gap;
                infoColRight.setLayoutParams(lpR);
            }
        }

        if (lastReport != null) {
            renderSpecCards(lastReport);
        }
    }

    void refresh() {
        currentState = DisplayHelper.getCurrentDisplay(activity);
        int fps = 60;
        try {
            android.view.Display disp = (android.os.Build.VERSION.SDK_INT >= 30)
                    ? activity.getDisplay()
                    : activity.getWindowManager().getDefaultDisplay();
            if (disp != null && disp.getRefreshRate() > 0f) {
                fps = Math.round(disp.getRefreshRate());
            }
        } catch (Throwable ignored) {
        }
        tvDisplayCurrent.setText("Current: " + currentState.portraitWidth + "×"
                + currentState.portraitHeight + " · " + currentState.dpi + " DPI · " + fps + " FPS");
        etWidth.setText(String.valueOf(currentState.portraitWidth));
        etHeight.setText(String.valueOf(currentState.portraitHeight));
        etDpi.setText(String.valueOf(currentState.dpi));

        int savedPreset = DisplayHelper.getSavedDisplayPreset(activity);
        boolean isSavedCustom = (savedPreset == PRESET_CUSTOM)
                && DisplayHelper.matchesSavedCustomDisplay(activity, currentState);
        if (currentState.portraitWidth == FHD_WIDTH && currentState.portraitHeight == FHD_HEIGHT && currentState.dpi == FHD_DPI) {
            selectedPreset = PRESET_FHD;
        } else if (currentState.portraitWidth == QHD_WIDTH && currentState.portraitHeight == QHD_HEIGHT && currentState.dpi == QHD_DPI) {
            selectedPreset = PRESET_2K;
        } else if (currentState.portraitWidth == UHD_WIDTH && currentState.portraitHeight == UHD_HEIGHT && currentState.dpi == UHD_DPI) {
            selectedPreset = PRESET_4K;
        } else if (isSavedCustom || DisplayHelper.hasDisplayOverride(activity)) {
            selectedPreset = PRESET_CUSTOM;
        } else {
            selectedPreset = PRESET_DEFAULT;
        }
        selectedRotation = DisplayHelper.getRotationMode(activity);
        updateSelectionStyles();
        refreshDeviceInfo();
    }

    void refreshDeviceInfo() {
        btnCopyInfo.setEnabled(false);
        btnCopyInfo.setAlpha(0.5f);
        if (infoColLeft != null && infoColLeft.getChildCount() == 0) {
            TextView loading = new TextView(activity);
            loading.setText("Loading specs...");
            loading.setTextColor(Color.parseColor("#8A909E"));
            loading.setTextSize(12f);
            infoColLeft.addView(loading);
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final DeviceInfoHelper.Report report = DeviceInfoHelper.collect(activity, host.isRootAvailable());
                final String plain = report.toPlainText();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        lastReport = report;
                        lastPlainSpecs = plain;
                        renderSpecCards(report);
                        btnCopyInfo.setEnabled(true);
                        btnCopyInfo.setAlpha(1f);
                    }
                });
            }
        });
    }

    private void renderSpecCards(DeviceInfoHelper.Report report) {
        if (infoColLeft == null || infoColRight == null) return;
        infoColLeft.removeAllViews();
        infoColRight.removeAllViews();

        float d = activity.getResources().getDisplayMetrics().density;
        int gap = (int) (10 * d);

        for (DeviceInfoHelper.SpecSection section : report.sections) {
            LinearLayout targetCol = (section.column == 0) ? infoColLeft : infoColRight;
            LinearLayout card = buildSpecCard(section, d);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (targetCol.getChildCount() > 0) {
                lp.topMargin = gap;
            }
            targetCol.addView(card, lp);
        }
    }

    private LinearLayout buildSpecCard(DeviceInfoHelper.SpecSection section, float d) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_card);
        int pad = (int) (14 * d);
        card.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(activity);
        title.setText(section.title.toUpperCase(java.util.Locale.US));
        title.setTextColor(Color.parseColor("#8A909E"));
        title.setTextSize(10.5f);
        title.setTypeface(null, Typeface.BOLD);
        title.setLetterSpacing(0.08f);
        card.addView(title);

        if (section.barPercent >= 0) {
            if (section.barCaption != null) {
                TextView cap = new TextView(activity);
                cap.setText(section.barCaption);
                cap.setTextColor(Color.parseColor("#F3F4F6"));
                cap.setTextSize(12.5f);
                cap.setTypeface(null, Typeface.BOLD);
                LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                capLp.topMargin = (int) (6 * d);
                card.addView(cap, capLp);
            }
            ProgressBar pb = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
            pb.setMax(100);
            pb.setProgress(section.barPercent);
            int fillColor = DeviceInfoHelper.barColor(section.barPercent, section.barMode);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFF1F232C);
            bg.setCornerRadius(4 * d);
            GradientDrawable fg = new GradientDrawable();
            fg.setColor(fillColor);
            fg.setCornerRadius(4 * d);
            LayerDrawable layers = new LayerDrawable(new android.graphics.drawable.Drawable[]{
                    bg, new ClipDrawable(fg, Gravity.LEFT, ClipDrawable.HORIZONTAL)
            });
            layers.setId(0, android.R.id.background);
            layers.setId(1, android.R.id.progress);
            pb.setProgressDrawable(layers);
            LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, (int) (6 * d));
            pbLp.topMargin = (int) (6 * d);
            pbLp.bottomMargin = (int) (4 * d);
            card.addView(pb, pbLp);
        }

        for (int i = 0; i < section.rows.size(); i++) {
            DeviceInfoHelper.SpecRow r = section.rows.get(i);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = (int) ((i == 0 ? 8 : 5) * d);

            TextView lbl = new TextView(activity);
            lbl.setText(r.label);
            lbl.setTextColor(Color.parseColor("#8A909E"));
            lbl.setTextSize(12f);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f);
            row.addView(lbl, lLp);

            TextView val = new TextView(activity);
            val.setText(r.value);
            val.setTextColor(r.valueColor != 0 ? r.valueColor : Color.parseColor("#F3F4F6"));
            val.setTextSize(12f);
            val.setGravity(Gravity.END);
            val.setSingleLine(true);
            val.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f);
            row.addView(val, vLp);

            card.addView(row, rLp);
        }

        return card;
    }

    void destroy() {
        executor.shutdownNow();
    }

    private void updateSelectionStyles() {
        int[] presetValues = {PRESET_DEFAULT, PRESET_FHD, PRESET_2K, PRESET_CUSTOM, PRESET_4K};
        for (int i = 0; i < presetButtons.length; i++) {
            boolean active = (presetValues[i] == selectedPreset);
            presetButtons[i].setBackgroundResource(active ? R.drawable.bg_pill_root : R.drawable.bg_pill_std);
            presetButtons[i].setTextColor(Color.parseColor(active ? "#30D158" : "#8A909E"));
        }
        int customVis = (selectedPreset == PRESET_CUSTOM) ? View.VISIBLE : View.GONE;
        layoutCustom.setVisibility(customVis);
        btnApply.setVisibility(customVis);

        int[] rotModes = {DisplayHelper.ROTATION_AUTO, DisplayHelper.ROTATION_LANDSCAPE, DisplayHelper.ROTATION_PORTRAIT};
        for (int i = 0; i < rotButtons.length; i++) {
            boolean active = (rotModes[i] == selectedRotation);
            rotButtons[i].setBackgroundResource(active ? R.drawable.bg_pill_root : R.drawable.bg_pill_std);
            rotButtons[i].setTextColor(Color.parseColor(active ? "#30D158" : "#8A909E"));
        }
    }
}
