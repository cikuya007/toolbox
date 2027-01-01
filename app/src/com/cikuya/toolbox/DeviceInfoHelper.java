package com.cikuya.toolbox;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.microedition.khronos.egl.EGL10;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.egl.EGLContext;
import javax.microedition.khronos.egl.EGLDisplay;
import javax.microedition.khronos.egl.EGLSurface;
import javax.microedition.khronos.opengles.GL10;

public class DeviceInfoHelper {

    public static final int BAR_NONE = 0;
    public static final int BAR_USAGE = 1;    // green <70, amber 70-89, red >=90
    public static final int BAR_BATTERY = 2;  // green >=50, amber 20-49, red <20

    public static final class SpecRow {
        public final String label;
        public final String value;
        public final int valueColor; // 0 = default primary text

        public SpecRow(String label, String value) {
            this(label, value, 0);
        }

        public SpecRow(String label, String value, int valueColor) {
            this.label = label;
            this.value = (value == null || value.trim().isEmpty()) ? "-" : value.trim();
            this.valueColor = valueColor;
        }
    }

    public static final class SpecSection {
        public final String title;
        public final int column; // 0 = left, 1 = right (for 2-column landscape layout)
        public final List<SpecRow> rows = new ArrayList<>();
        public int barPercent = -1;
        public int barMode = BAR_NONE;
        public String barCaption = null;

        public SpecSection(String title, int column) {
            this.title = title;
            this.column = column;
        }

        public SpecSection add(String label, String value) {
            rows.add(new SpecRow(label, value));
            return this;
        }

        public SpecSection add(String label, String value, int valueColor) {
            rows.add(new SpecRow(label, value, valueColor));
            return this;
        }

        public SpecSection setBar(int percent, int mode, String caption) {
            this.barPercent = Math.max(0, Math.min(100, percent));
            this.barMode = mode;
            this.barCaption = caption;
            return this;
        }
    }

    public static final class Report {
        public final String subtitle;
        public final List<SpecSection> sections;

        public Report(String subtitle, List<SpecSection> sections) {
            this.subtitle = subtitle;
            this.sections = sections;
        }

        public String toPlainText() {
            StringBuilder sb = new StringBuilder();
            sb.append("Device Info - ").append(subtitle).append("\n");
            for (SpecSection s : sections) {
                sb.append("\n[").append(s.title).append("]\n");
                for (SpecRow r : s.rows) {
                    sb.append(r.label).append(": ").append(r.value).append("\n");
                }
            }
            return sb.toString().trim();
        }
    }

    public static Report collect(Context context, boolean rootAvailable) {
        List<SpecSection> sections = new ArrayList<>();

        // 1. Device & OS (left column)
        String model = Build.MODEL != null ? Build.MODEL : "Unknown";
        String mfg = Build.MANUFACTURER != null ? Build.MANUFACTURER : "";
        String brand = Build.BRAND != null ? Build.BRAND : "";
        String subtitle = (!mfg.isEmpty() && !model.toLowerCase(Locale.US).startsWith(mfg.toLowerCase(Locale.US)))
                ? mfg + " " + model
                : model;

        SpecSection sys = new SpecSection("System", 0);
        sys.add("Model", model);
        sys.add("Manufacturer", mfg);
        sys.add("Brand", brand);
        sys.add("Device", Build.DEVICE);
        sys.add("Android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && Build.VERSION.SECURITY_PATCH != null
                && !Build.VERSION.SECURITY_PATCH.isEmpty()) {
            sys.add("Security Patch", Build.VERSION.SECURITY_PATCH);
        }
        sys.add("Build ID", Build.DISPLAY);
        sys.add("ABI", joinAbis());
        sys.add("Kernel", readKernelVersion());
        String selinux = readSelinuxStatus();
        if (selinux != null) {
            int seColor = "Enforcing".equalsIgnoreCase(selinux) ? 0xFF30D158 : 0xFFF59E0B;
            sys.add("SELinux", selinux, seColor);
        }
        String webview = readWebViewVersion(context);
        if (webview != null) {
            sys.add("WebView", webview);
        }
        sys.add("Uptime", formatUptime(SystemClock.elapsedRealtime()));
        boolean skipped = RootInstaller.isRootSkipped(context);
        if (skipped) {
            sys.add("Root", "Skipped", 0xFF9CA3AF);
        } else if (rootAvailable) {
            sys.add("Root", "Granted", 0xFF30D158);
        } else if (RootInstaller.hasSuBinary()) {
            sys.add("Root", "Available (not granted)", 0xFFF59E0B);
        } else {
            sys.add("Root", "Not available", 0xFF9CA3AF);
        }
        sections.add(sys);

        // 2. Processor & GPU (left column)
        SpecSection cpu = new SpecSection("Processor & GPU", 0);
        String soc = readSocName();
        if (soc != null && !soc.isEmpty()) {
            cpu.add("SoC / Hardware", soc);
        }
        int cores = Runtime.getRuntime().availableProcessors();
        cpu.add("CPU Cores", String.valueOf(cores));
        String freq = readCpuFreqRange(cores);
        if (freq != null) {
            cpu.add("Clock Speed", freq);
        }
        String[] gpu = readGpuInfo();
        if (gpu[0] != null) cpu.add("GPU Vendor", gpu[0]);
        if (gpu[1] != null) cpu.add("GPU Renderer", gpu[1]);
        if (gpu[2] != null) cpu.add("OpenGL ES", cleanGlVersion(gpu[2]));
        sections.add(cpu);

        // 3. Memory (RAM) (right column)
        SpecSection mem = new SpecSection("Memory", 1);
        long totalRam = 0;
        long availRam = 0;
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            totalRam = mi.totalMem;
            availRam = mi.availMem;
        }
        if (totalRam <= 0) {
            totalRam = readMemInfoKb("MemTotal") * 1024L;
        }
        if (availRam <= 0) {
            long availKb = readMemInfoKb("MemAvailable");
            if (availKb <= 0) availKb = readMemInfoKb("MemFree");
            availRam = availKb * 1024L;
        }
        if (totalRam > 0) {
            long usedRam = Math.max(0, totalRam - availRam);
            int pct = (int) Math.round((usedRam * 100.0) / totalRam);
            mem.setBar(pct, BAR_USAGE, formatBytes(usedRam) + " / " + formatBytes(totalRam) + " (" + pct + "%)");
            mem.add("Used RAM", formatBytes(usedRam), barColor(pct, BAR_USAGE));
            mem.add("Available RAM", formatBytes(availRam));
            mem.add("Total RAM", formatBytes(totalRam));
        } else {
            mem.add("RAM", "Unavailable");
        }
        sections.add(mem);

        // 4. Storage (right column)
        SpecSection storage = new SpecSection("Storage", 1);
        try {
            File dataDir = Environment.getDataDirectory();
            StatFs stat = new StatFs(dataDir.getPath());
            long total = stat.getTotalBytes();
            long free = stat.getAvailableBytes();
            long used = Math.max(0, total - free);
            int pct = total > 0 ? (int) Math.round((used * 100.0) / total) : 0;
            storage.setBar(pct, BAR_USAGE, formatBytes(used) + " / " + formatBytes(total) + " (" + pct + "%)");
            storage.add("Used", formatBytes(used), barColor(pct, BAR_USAGE));
            storage.add("Available", formatBytes(free));
            storage.add("Internal Total", formatBytes(total));
        } catch (Throwable t) {
            storage.add("Internal", "Unavailable");
        }
        sections.add(storage);

        // 5. Display (right column)
        SpecSection disp = new SpecSection("Display", 1);
        DisplayMetrics dm = new DisplayMetrics();
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        float refreshRate = 0f;
        if (wm != null) {
            Display d = wm.getDefaultDisplay();
            d.getRealMetrics(dm);
            refreshRate = d.getRefreshRate();
        } else {
            dm = context.getResources().getDisplayMetrics();
        }
        disp.add("Resolution", dm.widthPixels + " x " + dm.heightPixels + " px");
        disp.add("Density", dm.densityDpi + " dpi (" + String.format(Locale.US, "%.2fx", dm.density) + ")");
        if (refreshRate > 0f) {
            disp.add("Refresh Rate", String.format(Locale.US, "%.0f Hz", refreshRate));
        }
        int ori = context.getResources().getConfiguration().orientation;
        disp.add("Orientation", ori == Configuration.ORIENTATION_LANDSCAPE ? "Landscape" : "Portrait");
        sections.add(disp);

        // 6. Battery (right column)
        SpecSection bat = new SpecSection("Battery", 1);
        try {
            Intent bi = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int status = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                int temp = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
                int volt = bi.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
                String statusStr = batteryStatusLabel(status);
                if (level >= 0 && scale > 0) {
                    int pct = Math.round((level * 100f) / scale);
                    bat.setBar(pct, BAR_BATTERY, pct + "% • " + statusStr);
                    bat.add("Level", pct + "%", barColor(pct, BAR_BATTERY));
                }
                bat.add("Status", statusStr);
                if (temp > 0) {
                    bat.add("Temperature", String.format(Locale.US, "%.1f °C", temp / 10.0f));
                }
                if (volt > 0) {
                    bat.add("Voltage", volt + " mV");
                }
            } else {
                bat.add("Status", "Unavailable");
            }
        } catch (Throwable t) {
            bat.add("Status", "Unavailable");
        }
        sections.add(bat);

        return new Report(subtitle, sections);
    }

    public static int barColor(int percent, int mode) {
        if (mode == BAR_BATTERY) {
            if (percent >= 50) return 0xFF30D158;
            if (percent >= 20) return 0xFFF59E0B;
            return 0xFFEF4444;
        }
        if (percent >= 90) return 0xFFEF4444;
        if (percent >= 70) return 0xFFF59E0B;
        return 0xFF30D158;
    }

    private static String cleanGlVersion(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        int idx = s.indexOf(" v1.");
        if (idx > 0) return s.substring(0, idx).trim();
        if (s.length() > 28) {
            int sp = s.indexOf(' ', 14);
            if (sp > 0) return s.substring(0, sp).trim();
        }
        return s;
    }

    private static String readSelinuxStatus() {
        String val = readFirstLine("/sys/fs/selinux/enforce");
        if ("1".equals(val != null ? val.trim() : null)) return "Enforcing";
        if ("0".equals(val != null ? val.trim() : null)) return "Permissive";
        return null;
    }

    private static String readWebViewVersion(Context context) {
        PackageManager pm = context.getPackageManager();
        String[] pkgs = {"com.google.android.webview", "com.android.webview"};
        for (String pkg : pkgs) {
            try {
                PackageInfo info = pm.getPackageInfo(pkg, 0);
                if (info != null && info.versionName != null && !info.versionName.isEmpty()) {
                    return info.versionName;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String joinAbis() {
        if (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Build.SUPPORTED_ABIS.length; i++) {
                if (i > 0) sb.append(", ");
                sb.append(Build.SUPPORTED_ABIS[i]);
            }
            return sb.toString();
        }
        return Build.CPU_ABI;
    }

    private static String readKernelVersion() {
        String prop = System.getProperty("os.version");
        if (prop != null && !prop.trim().isEmpty()) {
            return prop.trim();
        }
        String line = readFirstLine("/proc/version");
        if (line != null) {
            String[] parts = line.split("\\s+");
            if (parts.length >= 3) return parts[2];
            return line;
        }
        return "-";
    }

    private static String readSocName() {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                String soc = Build.SOC_MODEL;
                if (soc != null && !soc.trim().isEmpty() && !"unknown".equalsIgnoreCase(soc.trim())) {
                    return soc.trim();
                }
            } catch (Throwable ignored) {
            }
        }
        String hw = readCpuInfoField("Hardware");
        if (hw != null) return hw;
        String modelName = readCpuInfoField("model name");
        if (modelName != null) return modelName;
        return Build.HARDWARE;
    }

    private static String readCpuInfoField(String targetKey) {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/cpuinfo"));
            String line;
            while ((line = br.readLine()) != null) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String key = line.substring(0, colon).trim();
                    if (key.equalsIgnoreCase(targetKey)) {
                        String val = line.substring(colon + 1).trim();
                        if (!val.isEmpty()) return val;
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (br != null) try { br.close(); } catch (Throwable ignored) {}
        }
        return null;
    }

    private static String readCpuFreqRange(int cores) {
        long minKhz = Long.MAX_VALUE;
        long maxKhz = 0;
        for (int i = 0; i < Math.min(cores, 16); i++) {
            long minVal = parseLongFile("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_min_freq");
            long maxVal = parseLongFile("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq");
            if (minVal > 0 && minVal < minKhz) minKhz = minVal;
            if (maxVal > maxKhz) maxKhz = maxVal;
        }
        if (maxKhz <= 0) return null;
        if (minKhz == Long.MAX_VALUE || minKhz <= 0) {
            return formatMhz(maxKhz);
        }
        return formatMhz(minKhz) + " – " + formatMhz(maxKhz);
    }

    private static String formatMhz(long khz) {
        double mhz = khz / 1000.0;
        if (mhz >= 1000.0) {
            return String.format(Locale.US, "%.2f GHz", mhz / 1000.0);
        }
        return Math.round(mhz) + " MHz";
    }

    private static long parseLongFile(String path) {
        String s = readFirstLine(path);
        if (s == null) return -1;
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static long readMemInfoKb(String field) {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/meminfo"));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith(field + ":")) {
                    String rest = line.substring(field.length() + 1).trim();
                    String[] parts = rest.split("\\s+");
                    if (parts.length > 0) {
                        return Long.parseLong(parts[0]);
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (br != null) try { br.close(); } catch (Throwable ignored) {}
        }
        return -1;
    }

    private static String readFirstLine(String path) {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader(path));
            return br.readLine();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (br != null) try { br.close(); } catch (Throwable ignored) {}
        }
    }

    private static String[] readGpuInfo() {
        String[] result = new String[]{null, null, null};
        EGL10 egl = null;
        EGLDisplay display = null;
        EGLSurface surface = null;
        EGLContext context = null;
        try {
            egl = (EGL10) javax.microedition.khronos.egl.EGLContext.getEGL();
            display = egl.eglGetDisplay(EGL10.EGL_DEFAULT_DISPLAY);
            if (display == EGL10.EGL_NO_DISPLAY) return result;
            int[] version = new int[2];
            if (!egl.eglInitialize(display, version)) return result;

            int[] configAttrs = {
                    EGL10.EGL_SURFACE_TYPE, EGL10.EGL_PBUFFER_BIT,
                    EGL10.EGL_RENDERABLE_TYPE, 4,
                    EGL10.EGL_RED_SIZE, 8,
                    EGL10.EGL_GREEN_SIZE, 8,
                    EGL10.EGL_BLUE_SIZE, 8,
                    EGL10.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] numConfig = new int[1];
            if (!egl.eglChooseConfig(display, configAttrs, configs, 1, numConfig) || numConfig[0] == 0) {
                return result;
            }
            int[] ctxAttrs = {0x3098, 2, EGL10.EGL_NONE};
            context = egl.eglCreateContext(display, configs[0], EGL10.EGL_NO_CONTEXT, ctxAttrs);
            if (context == null || context == EGL10.EGL_NO_CONTEXT) {
                return result;
            }
            int[] surfAttrs = {EGL10.EGL_WIDTH, 1, EGL10.EGL_HEIGHT, 1, EGL10.EGL_NONE};
            surface = egl.eglCreatePbufferSurface(display, configs[0], surfAttrs);
            if (surface == null || surface == EGL10.EGL_NO_SURFACE) {
                return result;
            }
            if (!egl.eglMakeCurrent(display, surface, surface, context)) {
                return result;
            }
            GL10 gl = (GL10) context.getGL();
            result[0] = gl.glGetString(GL10.GL_VENDOR);
            result[1] = gl.glGetString(GL10.GL_RENDERER);
            result[2] = gl.glGetString(GL10.GL_VERSION);
        } catch (Throwable ignored) {
        } finally {
            if (egl != null && display != null && display != EGL10.EGL_NO_DISPLAY) {
                try {
                    egl.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT);
                    if (surface != null && surface != EGL10.EGL_NO_SURFACE) {
                        egl.eglDestroySurface(display, surface);
                    }
                    if (context != null && context != EGL10.EGL_NO_CONTEXT) {
                        egl.eglDestroyContext(display, context);
                    }
                    egl.eglTerminate(display);
                } catch (Throwable ignored) {
                }
            }
        }
        return result;
    }

    private static String batteryStatusLabel(int status) {
        switch (status) {
            case BatteryManager.BATTERY_STATUS_CHARGING:
                return "Charging";
            case BatteryManager.BATTERY_STATUS_FULL:
                return "Full";
            case BatteryManager.BATTERY_STATUS_DISCHARGING:
                return "Discharging";
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING:
                return "Not charging";
            default:
                return "Unknown";
        }
    }

    private static String formatBytes(long bytes) {
        double gb = bytes / (1024.0 * 1024.0 * 1024.0);
        if (gb >= 1.0) {
            return String.format(Locale.US, "%.2f GB", gb);
        }
        double mb = bytes / (1024.0 * 1024.0);
        return String.format(Locale.US, "%.0f MB", mb);
    }

    private static String formatUptime(long ms) {
        long totalSec = Math.max(0, ms / 1000L);
        long days = totalSec / 86400L;
        long hours = (totalSec % 86400L) / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        if (days > 0) return days + "d " + hours + "h " + mins + "m";
        if (hours > 0) return hours + "h " + mins + "m";
        return mins + "m";
    }
}
