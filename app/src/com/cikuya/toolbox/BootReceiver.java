package com.cikuya.toolbox;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {
    private static final long BOOT_DISPLAY_DELAY_MS = 5500L;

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

        // Re-apply rotation & display settings in background
        final PendingResult pending = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean hasRoot = RootInstaller.checkRootIfAllowed(context);

                    if (needDisplay) {
                        // Wait briefly so VM/cloud-phone boot scripts finish resetting display
                        try {
                            Thread.sleep(BOOT_DISPLAY_DELAY_MS);
                        } catch (InterruptedException ignored) {
                        }
                        DisplayHelper.DisplayState cur = DisplayHelper.getCurrentDisplay(context);
                        int tw = savedDisp[0];
                        int th = savedDisp[1];
                        int td = savedDisp[2];
                        boolean needsChange = (cur.portraitWidth != tw || cur.portraitHeight != th || cur.dpi != td);
                        if (needsChange) {
                            DisplayHelper.Result dr = DisplayHelper.apply(context, tw, th, td, hasRoot);
                            if (dr.success) {
                                DisplayHelper.applyAnimationScales(context, hasRoot);
                                if (hasRoot && dr.instant) {
                                    DisplayHelper.restartSystemUi();
                                }
                            }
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
