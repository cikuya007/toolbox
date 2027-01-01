package com.cikuya.toolbox;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;
import android.os.Process;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

public class DisplayHelper {
    private static final String PREFS_NAME = "toolbox_prefs";
    private static final String KEY_LOCK_LANDSCAPE = "lock_landscape";
    private static final String KEY_ROTATION_MODE = "rotation_mode";
    private static final String KEY_DISPLAY_PRESET = "display_preset";
    private static final String KEY_CUSTOM_W = "display_custom_w";
    private static final String KEY_CUSTOM_H = "display_custom_h";
    private static final String KEY_CUSTOM_DPI = "display_custom_dpi";

    public static final int ROTATION_AUTO = 0;
    public static final int ROTATION_LANDSCAPE = 1;
    public static final int ROTATION_PORTRAIT = 2;

    public static final class DisplayState {
        public final int width;
        public final int height;
        public final int dpi;
        public final int portraitWidth;
        public final int portraitHeight;

        public DisplayState(int width, int height, int dpi) {
            this.width = width;
            this.height = height;
            this.dpi = dpi;
            this.portraitWidth = Math.min(width, height);
            this.portraitHeight = Math.max(width, height);
        }
    }

    public static final class Result {
        public final boolean success;
        public final boolean instant;
        public final String method;
        public final String message;

        public Result(boolean success, boolean instant, String method, String message) {
            this.success = success;
            this.instant = instant;
            this.method = method;
            this.message = message;
        }
    }

    public static DisplayState getCurrentDisplay(Context context) {
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        if (wm != null) {
            wm.getDefaultDisplay().getRealMetrics(dm);
        } else {
            dm = context.getResources().getDisplayMetrics();
        }
        return new DisplayState(dm.widthPixels, dm.heightPixels, dm.densityDpi);
    }

    public static boolean hasWriteSecureSettings(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    public static boolean hasWriteSettings(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return Settings.System.canWrite(context);
        }
        return true;
    }

    public static boolean hasOverlayPermission(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return Settings.canDrawOverlays(context);
        }
        return true;
    }

    public static int getRotationMode(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (prefs.contains(KEY_ROTATION_MODE)) {
            return prefs.getInt(KEY_ROTATION_MODE, ROTATION_AUTO);
        }
        return prefs.getBoolean(KEY_LOCK_LANDSCAPE, false) ? ROTATION_LANDSCAPE : ROTATION_AUTO;
    }

    public static void setRotationModePref(Context context, int mode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_ROTATION_MODE, mode)
                .putBoolean(KEY_LOCK_LANDSCAPE, mode == ROTATION_LANDSCAPE)
                .apply();
    }

    public static boolean isLandscapeLocked(Context context) {
        return getRotationMode(context) == ROTATION_LANDSCAPE;
    }

    public static void setLandscapeLockedPref(Context context, boolean locked) {
        setRotationModePref(context, locked ? ROTATION_LANDSCAPE : ROTATION_AUTO);
    }

    public static int getSavedDisplayPreset(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_DISPLAY_PRESET, 0);
    }

    public static int[] getSavedDisplayValues(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        int sw = prefs.getInt(KEY_CUSTOM_W, 0);
        int sh = prefs.getInt(KEY_CUSTOM_H, 0);
        int sd = prefs.getInt(KEY_CUSTOM_DPI, 0);
        if (sw > 0 && sh > 0 && sd > 0) {
            return new int[]{sw, sh, sd};
        }
        return null;
    }

    public static void saveDisplayPreset(Context context, int preset, int w, int h, int dpi) {
        SharedPreferences.Editor ed = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit();
        ed.putInt(KEY_DISPLAY_PRESET, preset);
        if (preset == 0) {
            ed.remove(KEY_CUSTOM_W);
            ed.remove(KEY_CUSTOM_H);
            ed.remove(KEY_CUSTOM_DPI);
        } else if (w > 0 && h > 0 && dpi > 0) {
            ed.putInt(KEY_CUSTOM_W, w);
            ed.putInt(KEY_CUSTOM_H, h);
            ed.putInt(KEY_CUSTOM_DPI, dpi);
        }
        ed.apply();
    }

    public static boolean matchesSavedCustomDisplay(Context context, DisplayState current) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        int sw = prefs.getInt(KEY_CUSTOM_W, 0);
        int sh = prefs.getInt(KEY_CUSTOM_H, 0);
        int sd = prefs.getInt(KEY_CUSTOM_DPI, 0);
        return sw > 0 && sh > 0 && sd > 0
                && current.portraitWidth == sw
                && current.portraitHeight == sh
                && current.dpi == sd;
    }

    public static boolean hasDisplayOverride(Context context) {
        try {
            String sizeForced = Settings.Global.getString(context.getContentResolver(), "display_size_forced");
            if (sizeForced != null && !sizeForced.trim().isEmpty()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            String densityForced = Settings.Secure.getString(context.getContentResolver(), "display_density_forced");
            if (densityForced != null && !densityForced.trim().isEmpty()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static void syncRotationService(Context context, boolean enable) {
        Intent svc = new Intent(context, RotationService.class);
        if (enable && hasOverlayPermission(context)) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(svc);
                } else {
                    context.startService(svc);
                }
            } catch (Throwable ignored) {
            }
        } else {
            try {
                context.stopService(svc);
            } catch (Throwable ignored) {
            }
        }
    }

    public static Result applySystemRotation(Context context, int mode, boolean tryRootFirst) {
        String lastError = "";
        if (tryRootFirst) {
            final String cmd;
            final String okMsg;
            if (mode == ROTATION_LANDSCAPE) {
                cmd = "settings put system accelerometer_rotation 0 && settings put system user_rotation 1";
                okMsg = "Landscape locked (root)";
            } else if (mode == ROTATION_PORTRAIT) {
                cmd = "settings put system accelerometer_rotation 0 && settings put system user_rotation 0";
                okMsg = "Portrait locked (root)";
            } else {
                cmd = "settings put system accelerometer_rotation 1";
                okMsg = "Rotation unlocked (root)";
            }
            RootInstaller.InstallResult rr = RootInstaller.runShell(cmd);
            if (rr.success) {
                return new Result(true, true, "Root", okMsg);
            }
            lastError = rr.message;
        }
        if (hasWriteSettings(context)) {
            try {
                if (mode == ROTATION_LANDSCAPE) {
                    Settings.System.putInt(context.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0);
                    Settings.System.putInt(context.getContentResolver(), Settings.System.USER_ROTATION, 1);
                    return new Result(true, true, "System Settings", "Landscape locked");
                } else if (mode == ROTATION_PORTRAIT) {
                    Settings.System.putInt(context.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0);
                    Settings.System.putInt(context.getContentResolver(), Settings.System.USER_ROTATION, 0);
                    return new Result(true, true, "System Settings", "Portrait locked");
                } else {
                    Settings.System.putInt(context.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 1);
                    return new Result(true, true, "System Settings", "Rotation unlocked");
                }
            } catch (Throwable t) {
                lastError = unwrapMessage(t);
            }
        } else if (!tryRootFirst) {
            lastError = "Needs Overlay or Modify system settings permission";
        }
        return new Result(false, false, "None", (lastError == null || lastError.isEmpty()) ? "Permission denied" : lastError);
    }

    public static Result setRotationMode(Context context, int mode, boolean tryRootFirst) {
        setRotationModePref(context, mode);
        boolean locked = (mode != ROTATION_AUTO);
        String label = mode == ROTATION_PORTRAIT ? "Portrait" : "Landscape";
        boolean overlayOk = false;
        if (locked && hasOverlayPermission(context)) {
            syncRotationService(context, true);
            overlayOk = true;
        } else if (!locked) {
            syncRotationService(context, false);
        }
        Result sysRes = applySystemRotation(context, mode, tryRootFirst);
        if (sysRes.success && overlayOk) {
            return new Result(true, true, sysRes.method + " + Overlay", label + " locked (auto-restore on reboot)");
        }
        if (overlayOk) {
            return new Result(true, true, "Overlay", label + " forced via overlay (auto-restore on reboot)");
        }
        if (sysRes.success) {
            return new Result(true, true, sysRes.method,
                    locked ? label + " locked (auto-restore on reboot)" : "Rotation lock disabled");
        }
        if (!locked) {
            return new Result(true, true, "Pref", "Rotation auto-lock disabled");
        }
        return sysRes;
    }

    public static Result apply(Context context, int width, int height, int dpi, boolean tryRootFirst) {
        String lastError = "";

        // 1. Root (instant via wm command)
        if (tryRootFirst) {
            String cmd = "wm size " + width + "x" + height + " && wm density " + dpi;
            RootInstaller.InstallResult rr = RootInstaller.runShell(cmd);
            if (rr.success) {
                return new Result(true, true, "Root", "Applied via root");
            }
            lastError = rr.message;
        }

        // 2. Non-root instant apply via IWindowManager (requires WRITE_SECURE_SETTINGS)
        if (hasWriteSecureSettings(context)) {
            try {
                applyViaWindowManager(width, height, dpi);
                return new Result(true, true, "WindowManager", "Applied without root");
            } catch (Throwable t) {
                lastError = unwrapMessage(t);
            }

            // 3. Fallback: persist in Settings tables (usually takes effect after reboot)
            try {
                Settings.Global.putString(context.getContentResolver(), "display_size_forced", width + "," + height);
                Settings.Secure.putString(context.getContentResolver(), "display_density_forced", String.valueOf(dpi));
                return new Result(true, false, "Settings", "Saved (reboot may be required)");
            } catch (Throwable t) {
                lastError = unwrapMessage(t);
            }
        } else if (!tryRootFirst) {
            lastError = "No root or WRITE_SECURE_SETTINGS permission";
        }

        if (lastError == null || lastError.isEmpty()) {
            lastError = "Permission denied";
        }
        return new Result(false, false, "None", lastError);
    }

    public static Result reset(Context context, boolean tryRootFirst) {
        String lastError = "";

        if (tryRootFirst) {
            RootInstaller.InstallResult rr = RootInstaller.runShell("wm size reset && wm density reset");
            if (rr.success) {
                return new Result(true, true, "Root", "Reset via root");
            }
            lastError = rr.message;
        }

        if (hasWriteSecureSettings(context)) {
            try {
                clearViaWindowManager();
                return new Result(true, true, "WindowManager", "Reset without root");
            } catch (Throwable t) {
                lastError = unwrapMessage(t);
            }

            try {
                Settings.Global.putString(context.getContentResolver(), "display_size_forced", null);
                Settings.Secure.putString(context.getContentResolver(), "display_density_forced", null);
                return new Result(true, false, "Settings", "Reset saved (reboot may be required)");
            } catch (Throwable t) {
                lastError = unwrapMessage(t);
            }
        } else if (!tryRootFirst) {
            lastError = "No root or WRITE_SECURE_SETTINGS permission";
        }

        if (lastError == null || lastError.isEmpty()) {
            lastError = "Permission denied";
        }
        return new Result(false, false, "None", lastError);
    }

    public static void applyAnimationScales(Context context, boolean tryRootFirst) {
        if (tryRootFirst) {
            RootInstaller.InstallResult rr = RootInstaller.runShell(
                    "settings put global window_animation_scale 0.5 && "
                            + "settings put global transition_animation_scale 0.5 && "
                            + "settings put global animator_duration_scale 0.5");
            if (rr.success) {
                return;
            }
        }
        if (hasWriteSecureSettings(context)) {
            try {
                Settings.Global.putFloat(context.getContentResolver(), "window_animation_scale", 0.5f);
                Settings.Global.putFloat(context.getContentResolver(), "transition_animation_scale", 0.5f);
                Settings.Global.putFloat(context.getContentResolver(), "animator_duration_scale", 0.5f);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void restartSystemUi() {
        RootInstaller.runShell(
                "sleep 0.2; PID=$(pidof com.android.systemui 2>/dev/null); "
                        + "if [ -n \"$PID\" ]; then kill $PID 2>/dev/null || true; "
                        + "else killall com.android.systemui 2>/dev/null || true; fi");
    }

    private static Object getWindowManagerService() throws Exception {
        Class<?> smClass = Class.forName("android.os.ServiceManager");
        Method getService = getHiddenMethod(smClass, "getService", String.class);
        IBinder binder = (IBinder) getService.invoke(null, "window");
        if (binder == null) {
            throw new IllegalStateException("WindowManager service unavailable");
        }
        Class<?> stubClass = Class.forName("android.view.IWindowManager$Stub");
        Method asInterface = getHiddenMethod(stubClass, "asInterface", IBinder.class);
        Object wm = asInterface.invoke(null, binder);
        if (wm == null) {
            throw new IllegalStateException("IWindowManager stub null");
        }
        return wm;
    }

    private static void applyViaWindowManager(int width, int height, int dpi) throws Exception {
        Object wm = getWindowManagerService();
        Class<?> wmClass = Class.forName("android.view.IWindowManager");
        int displayId = Display.DEFAULT_DISPLAY;
        int userId = Process.myUid() / 100000;

        Method setSize = getHiddenMethod(wmClass, "setForcedDisplaySize", int.class, int.class, int.class);
        setSize.invoke(wm, displayId, width, height);

        try {
            Method setDensityForUser = getHiddenMethod(
                    wmClass, "setForcedDisplayDensityForUser", int.class, int.class, int.class);
            setDensityForUser.invoke(wm, displayId, dpi, userId);
        } catch (NoSuchMethodException e) {
            Method setDensity = getHiddenMethod(wmClass, "setForcedDisplayDensity", int.class, int.class);
            setDensity.invoke(wm, displayId, dpi);
        }
    }

    private static void clearViaWindowManager() throws Exception {
        Object wm = getWindowManagerService();
        Class<?> wmClass = Class.forName("android.view.IWindowManager");
        int displayId = Display.DEFAULT_DISPLAY;
        int userId = Process.myUid() / 100000;

        Method clearSize = getHiddenMethod(wmClass, "clearForcedDisplaySize", int.class);
        clearSize.invoke(wm, displayId);

        try {
            Method clearDensityForUser = getHiddenMethod(
                    wmClass, "clearForcedDisplayDensityForUser", int.class, int.class);
            clearDensityForUser.invoke(wm, displayId, userId);
        } catch (NoSuchMethodException e) {
            Method clearDensity = getHiddenMethod(wmClass, "clearForcedDisplayDensity", int.class);
            clearDensity.invoke(wm, displayId);
        }
    }

    private static Method getHiddenMethod(Class<?> cls, String name, Class<?>... params) throws Exception {
        Method meta = Class.class.getDeclaredMethod("getDeclaredMethod", String.class, Class[].class);
        Method m = (Method) meta.invoke(cls, name, params);
        m.setAccessible(true);
        return m;
    }

    private static String unwrapMessage(Throwable t) {
        if (t instanceof InvocationTargetException && t.getCause() != null) {
            t = t.getCause();
        }
        String msg = t.getMessage();
        return (msg != null && !msg.isEmpty()) ? msg : t.getClass().getSimpleName();
    }
}
