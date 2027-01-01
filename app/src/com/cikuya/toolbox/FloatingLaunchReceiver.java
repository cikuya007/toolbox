package com.cikuya.toolbox;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Receiver invoked by com.cikuya.launcher when launching an app that the user
 * enabled in Toolbox's Multi-Window tab. Protected at OS level by signature
 * permission com.cikuya.toolbox.permission.LAUNCH_FLOATING across all API levels,
 * plus package allowlist and rate limiting.
 */
public class FloatingLaunchReceiver extends BroadcastReceiver {
    public static final String ACTION_LAUNCH_FLOATING = "com.cikuya.toolbox.ACTION_LAUNCH_FLOATING";
    public static final String EXTRA_PACKAGE = "package";
    private static final long MIN_INTERVAL_MS = 500L;
    private static final ConcurrentHashMap<String, Long> LAST_LAUNCH_MS = new ConcurrentHashMap<>();

    @Override
    public void onReceive(final Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!ACTION_LAUNCH_FLOATING.equals(intent.getAction())) return;

        final String pkg = intent.getStringExtra(EXTRA_PACKAGE);
        if (!RootInstaller.isValidPackageName(pkg)) return;
        if (!FreeformHelper.getSavedFloatingPackages(context).contains(pkg)) return;

        long now = SystemClock.elapsedRealtime();
        Long prev = LAST_LAUNCH_MS.put(pkg, now);
        if (prev != null && now - prev < MIN_INTERVAL_MS) return;

        final PendingResult pending = goAsync();
        final Context appCtx = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean useRoot = RootInstaller.checkRootIfAllowed(appCtx);
                    FreeformHelper.launch(appCtx, pkg, FreeformHelper.SLOT_CASCADE, useRoot);
                } catch (Throwable ignored) {
                } finally {
                    pending.finish();
                }
            }
        }).start();
    }
}
