package com.cikuya.toolbox;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Build;
import android.provider.Settings;
import android.view.Display;
import android.view.WindowManager;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class FreeformHelper {
    public static final int SLOT_FULLSCREEN = 0;
    public static final int SLOT_CENTER = 1;
    public static final int SLOT_TOP_LEFT = 2;
    public static final int SLOT_TOP_RIGHT = 3;
    public static final int SLOT_BOTTOM_LEFT = 4;
    public static final int SLOT_BOTTOM_RIGHT = 5;
    public static final int SLOT_TOP_HALF = 6;
    public static final int SLOT_BOTTOM_HALF = 7;
    public static final int SLOT_CASCADE = 8;
    public static final int SLOT_AUTO_GRID = 9;

    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int WINDOWING_MODE_FREEFORM = 5;
    private static final int FREEFORM_STACK_ID_LEGACY = 2;
    private static final String PREFS_NAME = "freeform_prefs";
    private static final String KEY_SAVED_FLOATING = "saved_floating_pkgs";
    private static final String KEY_WE_SET_IGNORE_ORIENT = "we_set_ignore_orient";
    public static final String GLOBAL_KEY_FLOATING_PKGS = "cikuya_floating_pkgs";

    public static Set<String> getSavedFloatingPackages(Context context) {
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return new HashSet<>(sp.getStringSet(KEY_SAVED_FLOATING, new HashSet<String>()));
    }

    public static void setPackageFloatingSaved(Context context, String packageName, boolean saved) {
        if (packageName == null || packageName.isEmpty()) return;
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Set<String> set = new HashSet<>(sp.getStringSet(KEY_SAVED_FLOATING, new HashSet<String>()));
        if (saved) {
            set.add(packageName);
        } else {
            set.remove(packageName);
        }
        sp.edit().putStringSet(KEY_SAVED_FLOATING, set).apply();
    }

    public static void clearAllSavedFloatingPackages(Context context) {
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        sp.edit().remove(KEY_SAVED_FLOATING).apply();
    }

    public static void syncSavedFloatingToGlobal(Context context, boolean useRoot) {
        Set<String> set = getSavedFloatingPackages(context);
        if (!set.isEmpty()) {
            if (useRoot && Build.VERSION.SDK_INT >= 31) {
            enableIgnoreOrientationRequestIfNeeded(context);
        }
        ensureFreeformSettings(context, useRoot);
        }
        StringBuilder sb = new StringBuilder();
        for (String pkg : set) {
            if (pkg == null || pkg.isEmpty()) continue;
            if (!pkg.matches("[a-zA-Z0-9._]+")) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(pkg);
        }
        String value = sb.toString();
        if (useRoot) {
            if (value.isEmpty()) {
                RootInstaller.runShell("settings delete global " + GLOBAL_KEY_FLOATING_PKGS);
            } else {
                RootInstaller.runShell("settings put global " + GLOBAL_KEY_FLOATING_PKGS + " " + shellQuote(value));
            }
            return;
        }
        if (DisplayHelper.hasWriteSecureSettings(context)) {
            try {
                Settings.Global.putString(context.getContentResolver(), GLOBAL_KEY_FLOATING_PKGS, value);
            } catch (Throwable ignored) {
            }
        }
    }

    public static final class Result {
        public final boolean success;
        public final String message;

        public Result(boolean success, String message) {
            this.success = success;
            this.message = message;
        }
    }

    public static void ensureFreeformSettings(Context context, boolean useRoot) {
        try {
            int ff = Settings.Global.getInt(context.getContentResolver(), "enable_freeform_support", 0);
            int fr = Settings.Global.getInt(context.getContentResolver(), "force_resizable_activities", 0);
            int nr = (Build.VERSION.SDK_INT >= 31)
                    ? Settings.Global.getInt(context.getContentResolver(), "enable_non_resizable_multi_window", 0)
                    : 1;
            if (ff == 1 && fr == 1 && nr == 1) {
                return;
            }
        } catch (Throwable ignored) {
        }
        if (useRoot) {
            RootInstaller.runShell(
                    "settings put global enable_freeform_support 1; "
                            + "settings put global force_resizable_activities 1; "
                            + "settings put global enable_non_resizable_multi_window 1"
            );
            enableIgnoreOrientationRequestIfNeeded(context);
            return;
        }
        if (DisplayHelper.hasWriteSecureSettings(context)) {
            try {
                Settings.Global.putInt(context.getContentResolver(), "enable_freeform_support", 1);
                Settings.Global.putInt(context.getContentResolver(), "force_resizable_activities", 1);
                if (Build.VERSION.SDK_INT >= 31) {
                    Settings.Global.putInt(context.getContentResolver(), "enable_non_resizable_multi_window", 1);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    public static Rect computeBounds(Context context, int slot) {
        return computeBounds(context, slot, 0);
    }

    public static Rect computeBounds(Context context, int slot, int existingFreeformCount) {
        Point size = getRealScreenSize(context);
        int w = size.x;
        int h = size.y;
        int top = getStatusBarHeight(context);
        int usableH = Math.max(100, h - top);
        int midX = w / 2;
        int midY = top + (usableH / 2);

        switch (slot) {
            case SLOT_AUTO_GRID: {
                int gridSlot = existingFreeformCount % 4;
                if (gridSlot == 0) return new Rect(0, top, midX, midY);
                if (gridSlot == 1) return new Rect(midX, top, w, midY);
                if (gridSlot == 2) return new Rect(0, midY, midX, h);
                return new Rect(midX, midY, w, h);
            }
            case SLOT_CASCADE: {
                float d = context.getResources().getDisplayMetrics().density;
                if (h > w) {
                    // On portrait hosts (Redfinger/UGPhone), keep floating game windows in 16:9 landscape
                    // and cascade vertically so login forms and controls stay wide and usable.
                    int winW = Math.round(w * 0.94f);
                    int winH = Math.min(Math.round(winW * 9f / 16f), Math.round(usableH * 0.55f));
                    int left = Math.max(0, (w - winW) / 2);
                    int availShiftY = Math.max(0, usableH - winH - Math.round(16f * d));
                    int stepY = Math.max(Math.round(48f * d), Math.min(Math.round(winH * 0.42f), availShiftY / 2));
                    int maxSteps = (stepY > 0) ? Math.max(1, (availShiftY / stepY) + 1) : 1;
                    int idx = existingFreeformCount % Math.min(6, maxSteps);
                    int startTop = top + Math.round(8f * d);
                    int cTop = startTop + (idx * stepY);
                    if (cTop + winH > h) cTop = Math.max(top, h - winH);
                    return new Rect(left, cTop, left + winW, cTop + winH);
                }
                int winW = Math.round(w * 0.68f);
                int winH = Math.round(usableH * 0.68f);
                int stepX = Math.round(36f * d);
                int stepY = Math.round(24f * d);
                int idx = existingFreeformCount % 6;
                int startLeft = Math.round(16f * d);
                int startTop = top + Math.round(8f * d);
                int left = startLeft + (idx * stepX);
                int cTop = startTop + (idx * stepY);
                if (left + winW > w) left = Math.max(0, w - winW);
                if (cTop + winH > h) cTop = Math.max(top, h - winH);
                return new Rect(left, cTop, left + winW, cTop + winH);
            }
            case SLOT_TOP_LEFT:
                return new Rect(0, top, midX, midY);
            case SLOT_TOP_RIGHT:
                return new Rect(midX, top, w, midY);
            case SLOT_BOTTOM_LEFT:
                return new Rect(0, midY, midX, h);
            case SLOT_BOTTOM_RIGHT:
                return new Rect(midX, midY, w, h);
            case SLOT_TOP_HALF:
                return new Rect(0, top, w, midY);
            case SLOT_BOTTOM_HALF:
                return new Rect(0, midY, w, h);
            case SLOT_CENTER: {
                int cw = Math.round(w * 0.72f);
                int ch = Math.round(usableH * 0.72f);
                int left = (w - cw) / 2;
                int cTop = top + (usableH - ch) / 2;
                return new Rect(left, cTop, left + cw, cTop + ch);
            }
            default:
                return new Rect(0, 0, w, h);
        }
    }

    public static Result launch(Context context, String packageName, int slot, boolean useRoot) {
        int existingCount = (useRoot && (slot == SLOT_CASCADE || slot == SLOT_AUTO_GRID))
                ? countOtherFreeformTasks(packageName)
                : 0;
        return launchInternal(context, packageName, slot, existingCount, useRoot);
    }

    public static Result launchAtCascadeIndex(Context context, String packageName, int cascadeIndex, boolean useRoot) {
        return launchInternal(context, packageName, SLOT_CASCADE, Math.max(0, cascadeIndex), useRoot);
    }

    private static void enableIgnoreOrientationRequestIfNeeded(Context context) {
        if (Build.VERSION.SDK_INT < 31) return;
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (sp.getBoolean(KEY_WE_SET_IGNORE_ORIENT, false)) return;
        RootInstaller.InstallResult check = RootInstaller.runShell("wm get-ignore-orientation-request");
        if (check.success && check.message != null && check.message.contains("true")) {
            return;
        }
        RootInstaller.InstallResult set = RootInstaller.runShell("wm set-ignore-orientation-request true");
        if (set.success) {
            sp.edit().putBoolean(KEY_WE_SET_IGNORE_ORIENT, true).apply();
        }
    }

    private static void restoreIgnoreOrientationRequestIfNeeded(Context context) {
        if (Build.VERSION.SDK_INT < 31) return;
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (!sp.getBoolean(KEY_WE_SET_IGNORE_ORIENT, false)) return;
        RootInstaller.runShell("wm set-ignore-orientation-request false");
        sp.edit().remove(KEY_WE_SET_IGNORE_ORIENT).apply();
    }

    public static int resetAllFreeformTasks(Context context, boolean useRoot) {
        if (!useRoot) {
            return 0;
        }
        restoreIgnoreOrientationRequestIfNeeded(context);
        RootInstaller.InstallResult res = RootInstaller.runShell("am stack list");
        if (!res.success || res.message == null || res.message.isEmpty()) {
            return 0;
        }
        int resetCount = 0;
        Pattern idPat = Pattern.compile("^(\\d+)\\s");
        String[] blocks = res.message.split("(?:RootTask|Stack) id=");
        for (String block : blocks) {
            if (!block.contains("mWindowingMode=freeform")) continue;
            Matcher m = idPat.matcher(block);
            if (m.find()) {
                String stackId = m.group(1);
                RootInstaller.InstallResult r = RootInstaller.runShell("am stack remove " + stackId);
                if (r.success) {
                    resetCount++;
                }
            }
        }
        return resetCount;
    }

    public static void removeFreeformStacksForPackage(String packageName) {
        if (packageName == null || packageName.isEmpty()) return;
        RootInstaller.InstallResult res = RootInstaller.runShell("am stack list");
        if (!res.success || res.message == null || res.message.isEmpty()) return;
        Pattern idPat = Pattern.compile("^(\\d+)\\s");
        String[] blocks = res.message.split("(?:RootTask|Stack) id=");
        for (String block : blocks) {
            if (!block.contains("mWindowingMode=freeform")) continue;
            if (!block.contains(packageName + "/")) continue;
            Matcher m = idPat.matcher(block);
            if (m.find()) {
                RootInstaller.runShell("am stack remove " + m.group(1));
            }
        }
    }

    private static Result launchInternal(Context context, String packageName, int slot,
                                         int existingCount, boolean useRoot) {
        if (packageName == null || packageName.isEmpty()) {
            return new Result(false, "Invalid package");
        }
        Intent launchIntent = context.getPackageManager().getLaunchIntentForPackage(packageName);
        if (launchIntent == null) {
            return new Result(false, "No launch activity");
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        if (slot == SLOT_FULLSCREEN) {
            if (useRoot && RootInstaller.isValidPackageName(packageName)) {
                removeFreeformStacksForPackage(packageName);
                try {
                    Thread.sleep(150);
                } catch (InterruptedException ignored) {
                }
                String comp = resolveComponentString(context, launchIntent, packageName);
                RootInstaller.InstallResult res = RootInstaller.runShell(
                        "am start --windowingMode " + WINDOWING_MODE_FULLSCREEN + " -n " + shellQuote(comp)
                );
                if (res.success) {
                    return new Result(true, "Opened fullscreen");
                }
            }
            try {
                context.startActivity(launchIntent);
                return new Result(true, "Opened fullscreen");
            } catch (Throwable t) {
                return new Result(false, t.getMessage());
            }
        }

        if (useRoot && Build.VERSION.SDK_INT >= 31) {
            enableIgnoreOrientationRequestIfNeeded(context);
        }
        ensureFreeformSettings(context, useRoot);
        Rect bounds = computeBounds(context, slot, existingCount);

        // Preferred root path: handles cold starts reliably across MuMu, UGPhone, and Redfinger.
        // 1) Launch with NO_ANIMATION + freeform windowingMode (and wait for taskId up to 3s).
        // 2) Force resizeable=2 + resize to exact bounds immediately.
        // 3) Re-verify after task settles (handles LXC/cloud-phone cold-start quirk and splash->main transitions
        //    that reset bounds or ignore the initial freeform flag on unattached tasks).
        if (useRoot && RootInstaller.isValidPackageName(packageName)) {
            boolean alreadyFreeformSized = isPackageInSizedFreeform(packageName);
            String comp = resolveComponentString(context, launchIntent, packageName);
            String pkgRegex = packageName.replace(".", "\\.");
            String targetBounds = "bounds=[" + bounds.left + "," + bounds.top + "][" + bounds.right + "," + bounds.bottom + "]";
            String cmd;
            if (alreadyFreeformSized) {
                cmd = "am start -f 0x10010000 --windowingMode " + WINDOWING_MODE_FREEFORM
                        + " -n " + shellQuote(comp) + " >/dev/null 2>&1";
            } else {
                String resizeCoords = bounds.left + " " + bounds.top + " " + bounds.right + " " + bounds.bottom;
                cmd = "am start -f 0x10010000 --windowingMode " + WINDOWING_MODE_FREEFORM
                        + " -n " + shellQuote(comp) + " >/dev/null 2>&1; "
                        + "ID=\"\"; i=0; while [ $i -lt 60 ]; do i=$((i+1)); "
                        + "ID=$(am stack list | sed -n 's/.*taskId=\\([0-9]*\\): " + pkgRegex + "\\/.*/\\1/p' | head -n 1); "
                        + "if [ -n \"$ID\" ]; then "
                        + "am task resizeable \"$ID\" 2 >/dev/null 2>&1; "
                        + "am task resize \"$ID\" " + resizeCoords + " >/dev/null 2>&1; "
                        + "break; fi; "
                        + "sleep 0.05; done; "
                        + "if [ -n \"$ID\" ]; then "
                        + "for wait_s in 0.35 0.6; do "
                        + "sleep $wait_s; "
                        + "INFO=$(am stack list | grep -B 1 \"taskId=$ID:\"); "
                        + "echo \"$INFO\" | grep -Fq \"mWindowingMode=freeform\" && echo \"$INFO\" | grep -Fq \"" + targetBounds + "\" && break; "
                        + "am start -f 0x10010000 --windowingMode " + WINDOWING_MODE_FREEFORM + " -n " + shellQuote(comp) + " >/dev/null 2>&1; "
                        + "am task resizeable \"$ID\" 2 >/dev/null 2>&1; "
                        + "am task resize \"$ID\" " + resizeCoords + " >/dev/null 2>&1; "
                        + "done; fi";
            }
            RootInstaller.InstallResult startRes = RootInstaller.runShell(cmd);
            if (startRes.success) {
                return new Result(true, "Opened floating");
            }
        }

        // Non-root fallback (same ActivityOptions + reflection method used by Taskbar)
        try {
            ActivityOptions options = ActivityOptions.makeBasic();
            if (Build.VERSION.SDK_INT >= 24) {
                options.setLaunchBounds(bounds);
            }
            applyWindowingModeOption(options);
            context.startActivity(launchIntent, options.toBundle());
            return new Result(true, "Opened floating");
        } catch (Throwable t) {
            return new Result(false, t.getMessage() != null ? t.getMessage() : "Unable to launch floating");
        }
    }

    private static void applyWindowingModeOption(ActivityOptions options) {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                Method m = ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class);
                m.invoke(options, WINDOWING_MODE_FREEFORM);
            } else if (Build.VERSION.SDK_INT >= 24) {
                Method m = ActivityOptions.class.getMethod("setLaunchStackId", int.class);
                m.invoke(options, FREEFORM_STACK_ID_LEGACY);
            }
        } catch (Throwable ignored) {
        }
    }

    private static String resolveComponentString(Context context, Intent launchIntent, String pkg) {
        ComponentName cn = launchIntent.getComponent();
        if (cn != null) {
            return cn.flattenToShortString();
        }
        RootInstaller.InstallResult res = RootInstaller.runShell(
                "cmd package resolve-activity --brief " + shellQuote(pkg) + " | tail -n 1"
        );
        if (res.success && res.message != null && res.message.contains("/")) {
            return res.message.trim();
        }
        return pkg;
    }

    private static boolean isPackageInSizedFreeform(String packageName) {
        if (packageName == null || packageName.isEmpty()) return false;
        RootInstaller.InstallResult res = RootInstaller.runShell("am stack list");
        if (!res.success || res.message == null || res.message.isEmpty()) return false;
        String[] blocks = res.message.split("(?:RootTask|Stack) id=");
        Pattern boundsPat = Pattern.compile("bounds=\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]");
        Pattern maxPat = Pattern.compile("mMaxBounds=Rect\\((\\d+),\\s*(\\d+)\\s*-\\s*(\\d+),\\s*(\\d+)\\)");
        for (String block : blocks) {
            if (!block.contains("mWindowingMode=freeform")) continue;
            if (!block.contains(packageName + "/")) continue;
            Matcher bm = boundsPat.matcher(block);
            Matcher mm = maxPat.matcher(block);
            if (bm.find() && mm.find()) {
                int bw = Integer.parseInt(bm.group(3)) - Integer.parseInt(bm.group(1));
                int bh = Integer.parseInt(bm.group(4)) - Integer.parseInt(bm.group(2));
                int mw = Integer.parseInt(mm.group(3)) - Integer.parseInt(mm.group(1));
                int mh = Integer.parseInt(mm.group(4)) - Integer.parseInt(mm.group(2));
                // Treat fullscreen-sized freeform tasks as needing resize
                if (bw < mw * 0.95f || bh < mh * 0.95f) {
                    return true;
                }
            } else {
                return true;
            }
        }
        return false;
    }

    private static int countOtherFreeformTasks(String excludePackage) {
        RootInstaller.InstallResult res = RootInstaller.runShell("am stack list");
        if (!res.success || res.message == null || res.message.isEmpty()) return 0;
        int count = 0;
        String[] blocks = res.message.split("(?:RootTask|Stack) id=");
        for (String block : blocks) {
            if (!block.contains("mWindowingMode=freeform")) continue;
            if (excludePackage != null && block.contains(excludePackage + "/")) continue;
            if (block.contains("taskId=")) {
                count++;
            }
        }
        return count;
    }

    private static String findTaskIdForPackage(String packageName) {
        RootInstaller.InstallResult res = RootInstaller.runShell("am stack list");
        if (!res.success || res.message == null || res.message.isEmpty()) {
            res = RootInstaller.runShell("dumpsys activity activities");
        }
        if (!res.success || res.message == null) return null;

        String escaped = Pattern.quote(packageName);
        Pattern p = Pattern.compile("taskId=(\\d+):\\s*" + escaped + "/");
        Matcher m = p.matcher(res.message);
        if (m.find()) {
            return m.group(1);
        }
        Pattern p2 = Pattern.compile("Task\\{[^}]*#(\\d+)[^}]*A=[^}]*" + escaped);
        Matcher m2 = p2.matcher(res.message);
        if (m2.find()) {
            return m2.group(1);
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static Point getRealScreenSize(Context context) {
        Point pt = new Point(1280, 720);
        try {
            WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                Display d = wm.getDefaultDisplay();
                if (d != null) {
                    d.getRealSize(pt);
                    return pt;
                }
            }
        } catch (Throwable ignored) {
        }
        pt.x = context.getResources().getDisplayMetrics().widthPixels;
        pt.y = context.getResources().getDisplayMetrics().heightPixels;
        return pt;
    }

    private static int getStatusBarHeight(Context context) {
        int resId = context.getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (resId > 0) {
            return context.getResources().getDimensionPixelSize(resId);
        }
        return Math.round(24f * context.getResources().getDisplayMetrics().density);
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
