package com.cikuya.toolbox;

/**
 * Shared display preset dimensions and suite package/component constants.
 */
final class DisplayConstants {
    static final int PRESET_DEFAULT = 0;
    static final int PRESET_FHD = 1;
    static final int PRESET_2K = 2;
    static final int PRESET_CUSTOM = 3;
    static final int PRESET_4K = 4;

    static final int FHD_WIDTH = 1080;
    static final int FHD_HEIGHT = 1920;
    static final int FHD_DPI = 240;

    static final int QHD_WIDTH = 1440;
    static final int QHD_HEIGHT = 2560;
    static final int QHD_DPI = 320;

    static final int UHD_WIDTH = 2160;
    static final int UHD_HEIGHT = 3840;
    static final int UHD_DPI = 480;

    static final String LAUNCHER_COMPONENT = "com.cikuya.launcher/com.cikuya.launcher.MainActivity";
    static final String KBOARD_PKG = "com.cikuya.keyboard";
    static final String KBOARD_IME = "com.cikuya.keyboard/.KBoard";
    static final String GBOARD_PKG = "com.google.android.inputmethod.latin";

    private DisplayConstants() {
    }
}
