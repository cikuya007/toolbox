package com.cikuya.toolbox;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Short-lived boot watchdog that re-applies saved display resolution/DPI and rotation
 * across multiple checkpoints (~15s total) so cloud phones like UGPhone that reset
 * display settings several seconds after BOOT_COMPLETED are cleanly overridden.
 * Stops itself automatically once finished (0 background RAM overhead).
 */
public class BootRestoreService extends Service {
    static final String EXTRA_NEED_DISPLAY = "need_display";
    static final String EXTRA_NEED_ROTATION = "need_rotation";

    private static final String CHANNEL_ID = "boot_restore_channel";
    private static final int NOTIFICATION_ID = 102;
    // Cumulative check times after boot: 3s, 6s, 10s, 15s
    private static final long[] CHECK_DELAYS_MS = {3000L, 3000L, 4000L, 5000L};

    private final AtomicBoolean running = new AtomicBoolean(false);

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, final int startId) {
        final boolean needDisplay = intent != null && intent.getBooleanExtra(EXTRA_NEED_DISPLAY, false);
        final boolean needRotation = intent != null && intent.getBooleanExtra(EXTRA_NEED_ROTATION, false);

        if (!needDisplay && !needRotation) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        Notification notif = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, notif);
            }
        } catch (Throwable ignored) {
        }

        if (!running.compareAndSet(false, true)) {
            return START_NOT_STICKY;
        }

        final Context appCtx = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final int rotMode = DisplayHelper.getRotationMode(appCtx);
                    final int dispPreset = DisplayHelper.getSavedDisplayPreset(appCtx);
                    final int[] savedDisp = DisplayHelper.getSavedDisplayValues(appCtx);
                    boolean doDisplay = needDisplay && dispPreset != 0 && savedDisp != null;
                    boolean doRotation = needRotation && rotMode != DisplayHelper.ROTATION_AUTO;

                    boolean animApplied = false;
                    for (long delayMs : CHECK_DELAYS_MS) {
                        try {
                            Thread.sleep(delayMs);
                        } catch (InterruptedException e) {
                            break;
                        }

                        boolean hasRoot = RootInstaller.checkRootIfAllowed(appCtx);

                        if (doDisplay) {
                            DisplayHelper.DisplayState cur = DisplayHelper.getCurrentDisplay(appCtx);
                            int tw = savedDisp[0];
                            int th = savedDisp[1];
                            int td = savedDisp[2];
                            boolean needsChange = (cur.portraitWidth != tw
                                    || cur.portraitHeight != th
                                    || cur.dpi != td);
                            if (needsChange) {
                                DisplayHelper.Result dr = DisplayHelper.apply(appCtx, tw, th, td, hasRoot);
                                if (dr.success) {
                                    if (!animApplied) {
                                        DisplayHelper.applyAnimationScales(appCtx, hasRoot);
                                        animApplied = true;
                                    }
                                    if (hasRoot && dr.instant) {
                                        DisplayHelper.restartSystemUi();
                                    }
                                }
                            }
                        }

                        if (doRotation) {
                            DisplayHelper.applySystemRotation(appCtx, rotMode, hasRoot);
                        }
                    }
                } finally {
                    running.set(false);
                    stopSelf(startId);
                }
            }
        }).start();

        return START_NOT_STICKY;
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Boot Display Restore", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification.Builder builder = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_stat_toolbox)
                .setContentTitle("Toolbox")
                .setContentText("Restoring display settings...")
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_LOW);
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return builder.build();
    }
}
