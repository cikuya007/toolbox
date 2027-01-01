# Toolbox

Lightweight Android utility toolbox for emulators and cloud phones with an all-in-one 8-tile Home launchpad (`2×4` portrait, `4×2` landscape) and focused full-width sub-pages.

## Key Features

- **AIO Home**: live status (`Root` / `Manual`, resolution, DPI, FPS), 8 feature tiles, `v1.0.0 · ABI` footer, and About/Updates button
- **Multi-Window**: freeform launcher (16:9 landscape in portrait host, Android 12+ ignore-orientation support, long-press fullscreen)
- **APK Cloner**: manifest/ARSC patch (`sensorLandscape` for games), v2 signing, return-to-list flow, and auto-folder sync with `com.cikuya.launcher`
- **Install / XAPK**: built-in package picker (Internal & external SD card detection, real app icons, no DocumentsUI dependency) for `.apk`, `.xapk`, `.apks`, `.apkm` with ABI check, OBB copy, and root silent install
- **Suite Apps**: one-tap install/update for `Launcher`, `Keyboard`, `Notepad`, and `Browser`
- **Apps & Debloat**: filters, enable/disable, uninstall, quick app actions, and `Standard` / `Full` debloat presets (incl. `com.android.launcher3`)
- **Display & About**: resolution/orientation presets with live FPS, device info, GitHub link, and self-update checker
- **Terminal**: embedded compact root-ready PTY terminal (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`)

## Requirements

- **JDK 8+** (`javac` and `keytool` in `PATH`; compiles with `--release 8`)
- **Android SDK** with:
  - `build-tools` containing `aidl`, `aapt2`, `d8`, `zipalign`, and `apksigner`
  - `platforms/android-<api>/` containing `android.jar` and `framework.aidl`
- `zip` utility in `PATH`
- `ANDROID_HOME` or `ANDROID_SDK_ROOT` set (auto-detected from common macOS/Linux paths if unset)
- Prebuilt native libraries are already included in `app/lib/` (Android NDK 28+ is only needed if you modify `app/jni/`)

## Build

Run the build script to compile AIDL stubs, resources, Java sources, package native libs, align, and sign the APK:

```bash
./build.sh
```

Output: `dist/toolbox.apk`

Without a signing config, the script generates a temporary debug keystore at `build/debug.keystore`.

### Release Signing (Optional)

1. Copy the example config (gitignored):
   ```bash
   cp keystore.properties.example keystore.properties
   ```
2. Fill in `storeFile`, `keyAlias`, `storePassword`, and `keyPassword`.
3. Run `./build.sh`.

You can also pass signing config via environment variables: `KEYSTORE_PATH`, `KEY_ALIAS`, `KEYSTORE_PASS`, and `KEY_PASS`.

### Environment Variables

| Variable | Description |
|---|---|
| `OUT_APK` | Output APK path (default: `dist/toolbox.apk`) |
| `ANDROID_HOME` / `ANDROID_SDK_ROOT` | Path to Android SDK |
| `BUILD_TOOLS_VERSION` | Specific build-tools version (default: latest installed) |
| `COMPILE_SDK` | Specific platform API level (default: latest installed) |

## Install via ADB

```bash
adb install -r dist/toolbox.apk
```
