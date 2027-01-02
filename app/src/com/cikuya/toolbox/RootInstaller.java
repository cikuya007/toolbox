package com.cikuya.toolbox;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public class RootInstaller {
    private static final String PREFS_NAME = "toolbox_prefs";
    private static final String KEY_ROOT_MODE = "root_prompt_mode";
    private static final String KEY_DISABLED_BY_TOOLBOX = "disabled_by_toolbox";
    public static final String MODE_ASK = "ask";
    public static final String MODE_ALLOW = "allow";
    public static final String MODE_SKIP = "skip";
    private static final long DEFAULT_TIMEOUT_SEC = 30L;
    private static final long INSTALL_TIMEOUT_SEC = 180L;
    private static final Pattern PKG_PATTERN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$");

    private static final String[] SU_PATHS = {
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/debug_ramdisk/su",
            "/vendor/bin/su"
    };

    public static boolean isValidPackageName(String pkg) {
        return pkg != null && pkg.length() <= 255 && PKG_PATTERN.matcher(pkg).matches();
    }

    public static String shellQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String findSu() {
        for (String path : SU_PATHS) {
            if (new File(path).exists()) {
                return path;
            }
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(":")) {
                if (dir.isEmpty()) continue;
                File cand = new File(dir, "su");
                if (cand.isFile() && cand.canExecute()) {
                    return cand.getAbsolutePath();
                }
            }
        }
        return null;
    }

    public static boolean hasSuBinary() {
        return findSu() != null;
    }

    public static String getRootMode(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_ROOT_MODE, MODE_ASK);
    }

    public static void setRootMode(Context context, String mode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ROOT_MODE, mode)
                .apply();
    }

    public static boolean isRootSkipped(Context context) {
        return MODE_SKIP.equals(getRootMode(context));
    }

    public static Set<String> getDisabledByToolbox(Context context) {
        Set<String> stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getStringSet(KEY_DISABLED_BY_TOOLBOX, null);
        return stored == null ? new HashSet<String>() : new HashSet<String>(stored);
    }

    public static void markDisabledByToolbox(Context context, String packageName) {
        if (packageName == null || packageName.isEmpty()) return;
        Set<String> set = getDisabledByToolbox(context);
        if (set.add(packageName)) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putStringSet(KEY_DISABLED_BY_TOOLBOX, set)
                    .apply();
        }
    }

    public static void unmarkDisabledByToolbox(Context context, String packageName) {
        if (packageName == null || packageName.isEmpty()) return;
        Set<String> set = getDisabledByToolbox(context);
        if (set.remove(packageName)) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putStringSet(KEY_DISABLED_BY_TOOLBOX, set)
                    .apply();
        }
    }

    public static void retainDisabledByToolbox(Context context, Set<String> activeDisabledPackages) {
        Set<String> stored = getDisabledByToolbox(context);
        if (stored.retainAll(activeDisabledPackages)) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putStringSet(KEY_DISABLED_BY_TOOLBOX, stored)
                    .apply();
        }
    }

    public static boolean checkRootIfAllowed(Context context) {
        if (isRootSkipped(context)) {
            return false;
        }
        return checkRootAvailable();
    }

    public static boolean checkRootAvailable() {
        InstallResult res = runShellWithTimeout("id", 10L);
        return res.success && res.message.contains("uid=0");
    }

    /**
     * Verifies that an APK file is signed by the same certificate(s) as this Toolbox app.
     * Used before silent root installs of Toolbox self-updates and official suite APKs.
     */
    public static boolean verifySameSigner(Context context, File apkFile) {
        if (context == null || apkFile == null || !apkFile.isFile()) {
            return false;
        }
        try {
            PackageManager pm = context.getPackageManager();
            int flags = (Build.VERSION.SDK_INT >= 28)
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo selfInfo = pm.getPackageInfo(context.getPackageName(), flags);
            PackageInfo apkInfo = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), flags);
            Set<String> selfCerts = extractCertSha256Set(selfInfo);
            Set<String> apkCerts = extractCertSha256Set(apkInfo);
            if (selfCerts.isEmpty() || apkCerts.isEmpty()) {
                return false;
            }
            for (String hash : apkCerts) {
                if (!selfCerts.contains(hash)) {
                    return false;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static Set<String> extractCertSha256Set(PackageInfo pi) {
        Set<String> hashes = new HashSet<>();
        if (pi == null) return hashes;
        try {
            Signature[] sigs = null;
            if (Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) {
                SigningInfo si = pi.signingInfo;
                sigs = si.hasMultipleSigners()
                        ? si.getApkContentsSigners()
                        : si.getSigningCertificateHistory();
            } else {
                sigs = pi.signatures;
            }
            if (sigs == null || sigs.length == 0) return hashes;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Signature sig : sigs) {
                if (sig == null) continue;
                md.reset();
                byte[] digest = md.digest(sig.toByteArray());
                StringBuilder sb = new StringBuilder(digest.length * 2);
                for (byte b : digest) {
                    int v = b & 0xFF;
                    sb.append(Character.forDigit(v >>> 4, 16));
                    sb.append(Character.forDigit(v & 0x0F, 16));
                }
                hashes.add(sb.toString());
            }
        } catch (Throwable ignored) {
            hashes.clear();
        }
        return hashes;
    }

    public static InstallResult installSilent(File apkFile) {
        if (apkFile == null || !apkFile.isFile()) {
            return new InstallResult(false, "APK file missing");
        }
        String src = shellQuote(apkFile.getAbsolutePath());
        long size = apkFile.length();
        // Pipe directly via stdin to avoid world-writable /data/local/tmp staging files.
        String cmd = "pm install -r -S " + size + " < " + src;
        InstallResult res = runShellWithTimeout(cmd, INSTALL_TIMEOUT_SEC);
        if (res.success && res.message.contains("Success")) {
            return new InstallResult(true, "Success");
        }
        // Fallback for older ROMs: stage inside a root-owned 0700 mktemp directory.
        String fbCmd = "umask 077 && D=$(mktemp -d /data/local/tmp/cikuya_inst.XXXXXX) && "
                + "[ ! -L \"$D\" ] && chmod 700 \"$D\" && "
                + "T=\"$D/pkg.apk\" && cp " + src + " \"$T\" && chmod 600 \"$T\" && "
                + "pm install -r \"$T\"; RC=$?; rm -rf \"$D\"; exit $RC";
        InstallResult fb = runShellWithTimeout(fbCmd, INSTALL_TIMEOUT_SEC);
        if (fb.success && fb.message.contains("Success")) {
            return new InstallResult(true, "Success");
        }
        return fb.message.isEmpty() ? res : fb;
    }

    public static InstallResult runShell(String command) {
        return runShellWithTimeout(command, DEFAULT_TIMEOUT_SEC);
    }

    public static InstallResult runShellWithTimeout(String command, long timeoutSec) {
        String su = findSu();
        if (su == null) {
            return new InstallResult(false, "su not found");
        }
        Process proc = null;
        try {
            proc = new ProcessBuilder(su, "-c", command).redirectErrorStream(true).start();
            final Process pRef = proc;
            final StringBuilder outBuf = new StringBuilder();
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(pRef.getInputStream()))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (outBuf.length() > 0) outBuf.append('\n');
                            outBuf.append(line);
                        }
                    } catch (Exception ignored) {
                    }
                }
            });
            reader.start();

            boolean finished;
            if (Build.VERSION.SDK_INT >= 26) {
                finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS);
            } else {
                reader.join(timeoutSec * 1000L);
                finished = !reader.isAlive();
                if (finished) {
                    proc.waitFor();
                }
            }
            if (!finished) {
                if (Build.VERSION.SDK_INT >= 26) {
                    proc.destroyForcibly();
                } else {
                    proc.destroy();
                }
                return new InstallResult(false, "Root command timed out");
            }
            reader.join(2000L);
            String output = outBuf.toString().trim();
            int code = proc.exitValue();
            if (code == 0) {
                return new InstallResult(true, output);
            }
            return new InstallResult(false, output.isEmpty() ? ("Exit code " + code) : output);
        } catch (Exception e) {
            return new InstallResult(false, e.getMessage());
        } finally {
            if (proc != null) proc.destroy();
        }
    }

    public static class InstallResult {
        public final boolean success;
        public final String message;

        public InstallResult(boolean success, String message) {
            this.success = success;
            this.message = message;
        }
    }
}
