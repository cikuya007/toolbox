package com.cikuya.toolbox;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

public class RotationService extends Service {
    private static final String CHANNEL_ID = "rotation_lock_channel";
    private static final int NOTIFICATION_ID = 101;

    private WindowManager windowManager;
    private View overlayView;
    private WindowManager.LayoutParams overlayParams;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        int mode = DisplayHelper.getRotationMode(this);
        if (mode == DisplayHelper.ROTATION_AUTO) {
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification notif = buildNotification(mode);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, notif);
            }
        } catch (Throwable ignored) {
        }

        attachOrUpdateOverlay(mode);
        return START_STICKY;
    }

    private void attachOrUpdateOverlay(int mode) {
        int targetOri = (mode == DisplayHelper.ROTATION_PORTRAIT)
                ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;

        if (overlayView != null && overlayParams != null && windowManager != null) {
            if (overlayParams.screenOrientation != targetOri) {
                overlayParams.screenOrientation = targetOri;
                try {
                    windowManager.updateViewLayout(overlayView, overlayParams);
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }
        try {
            windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            if (windowManager == null) {
                stopSelf();
                return;
            }
            overlayView = new View(this);
            int type = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY;
            overlayParams = new WindowManager.LayoutParams(
                    0,
                    0,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            overlayParams.gravity = Gravity.TOP | Gravity.LEFT;
            overlayParams.screenOrientation = targetOri;
            windowManager.addView(overlayView, overlayParams);
        } catch (Throwable t) {
            overlayView = null;
            overlayParams = null;
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        if (windowManager != null && overlayView != null) {
            try {
                windowManager.removeView(overlayView);
            } catch (Throwable ignored) {
            }
            overlayView = null;
            overlayParams = null;
        }
        super.onDestroy();
    }

    private Notification buildNotification(int mode) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int piFlags = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        "Rotation Lock",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }

        String text = (mode == DisplayHelper.ROTATION_PORTRAIT)
                ? "Portrait lock active"
                : "Landscape lock active";

        builder.setSmallIcon(R.drawable.ic_stat_toolbox)
                .setContentTitle("Toolbox")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true);

        return builder.build();
    }
}
