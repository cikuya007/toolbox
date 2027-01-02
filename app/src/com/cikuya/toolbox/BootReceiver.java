package com.cikuya.toolbox;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(final Context context, Intent intent) {
        if (intent == null) return;
        final String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }

        final int rotMode = DisplayHelper.getRotationMode(context);
        final int dispPreset = DisplayHelper.getSavedDisplayPreset(context);
        final int[] savedDisp = DisplayHelper.getSavedDisplayValues(context);
        final boolean needDisplay = Intent.ACTION_BOOT_COMPLETED.equals(action)
                && dispPreset != 0
                && savedDisp != null;
        final boolean needRotation = (rotMode != DisplayHelper.ROTATION_AUTO);

        if (!needRotation && !needDisplay) {
            return;
        }

        // Start overlay service immediately (no root needed if overlay permission granted)
        if (needRotation) {
            DisplayHelper.syncRotationService(context, true);
        }

        // Delegate multi-checkpoint restore (~15s) to BootRestoreService so we don't hit
        // BroadcastReceiver's ~10s goAsync() limit or lose races against cloud-phone resets.
        Intent svc = new Intent(context, BootRestoreService.class);
        svc.putExtra(BootRestoreService.EXTRA_NEED_DISPLAY, needDisplay);
        svc.putExtra(BootRestoreService.EXTRA_NEED_ROTATION, needRotation);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(svc);
            } else {
                context.startService(svc);
            }
        } catch (Throwable t) {
            // Fallback single-shot inside goAsync() if a ROM blocks service launch at boot
            final PendingResult pending = goAsync();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        boolean hasRoot = RootInstaller.checkRootIfAllowed(context);
                        if (needDisplay) {
                            DisplayHelper.Result dr = DisplayHelper.apply(
                                    context, savedDisp[0], savedDisp[1], savedDisp[2], hasRoot);
                            if (dr.success && hasRoot && dr.instant) {
                                DisplayHelper.applyAnimationScales(context, true);
                                DisplayHelper.restartSystemUi();
                            }
                        }
                        if (needRotation) {
                            DisplayHelper.applySystemRotation(context, rotMode, hasRoot);
                        }
                    } finally {
                        pending.finish();
                    }
                }
            }).start();
        }
    }
}
