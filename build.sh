#!/usr/bin/env bash
set -euo pipefail

REPO_DIR="$(cd "$(dirname "$0")" && pwd)"
APP_DIR="${REPO_DIR}/app"
BUILD_DIR="${REPO_DIR}/build"
DIST_DIR="${REPO_DIR}/dist"
OUT_APK="${OUT_APK:-${DIST_DIR}/toolbox.apk}"

PROPS_FILE="${REPO_DIR}/keystore.properties"
if [ -f "${PROPS_FILE}" ]; then
    while IFS='=' read -r key value || [ -n "${key}" ]; do
        key="${key#"${key%%[![:space:]]*}"}"
        key="${key%"${key##*[![:space:]]}"}"
        value="${value#"${value%%[![:space:]]*}"}"
        value="${value%"${value##*[![:space:]]}"}"
        value="${value%$'\r'}"
        [[ -z "${key}" || "${key}" == \#* ]] && continue
        case "${key}" in
            storeFile)     KEYSTORE_PATH="${KEYSTORE_PATH:-${value}}" ;;
            keyAlias)      KEY_ALIAS="${KEY_ALIAS:-${value}}" ;;
            storePassword) KEYSTORE_PASS="${KEYSTORE_PASS:-${value}}" ;;
            keyPassword)   KEY_PASS="${KEY_PASS:-${value}}" ;;
        esac
    done < "${PROPS_FILE}"
fi

if [ -n "${KEYSTORE_PATH:-}" ] && [[ "${KEYSTORE_PATH}" != /* ]]; then
    KEYSTORE_PATH="${REPO_DIR}/${KEYSTORE_PATH}"
fi

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "${SDK_ROOT}" ]; then
    for candidate in \
        "/opt/homebrew/share/android-commandlinetools" \
        "${HOME}/Library/Android/sdk" \
        "${HOME}/Android/Sdk"; do
        if [ -d "${candidate}" ]; then
            SDK_ROOT="${candidate}"
            break
        fi
    done
fi

if [ -z "${SDK_ROOT}" ] || [ ! -d "${SDK_ROOT}" ]; then
    echo "Error: Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT." >&2
    exit 1
fi

if [ -n "${BUILD_TOOLS_VERSION:-}" ]; then
    BUILD_TOOLS="${SDK_ROOT}/build-tools/${BUILD_TOOLS_VERSION}"
else
    LATEST_BT="$(ls -1 "${SDK_ROOT}/build-tools" 2>/dev/null | sort -V | tail -n 1 || true)"
    BUILD_TOOLS="${SDK_ROOT}/build-tools/${LATEST_BT}"
fi

if [ -n "${COMPILE_SDK:-}" ]; then
    PLATFORM_DIR="${SDK_ROOT}/platforms/android-${COMPILE_SDK}"
else
    LATEST_PLATFORM="$(ls -1 "${SDK_ROOT}/platforms" 2>/dev/null | grep '^android-' | sort -V | tail -n 1 || true)"
    PLATFORM_DIR="${SDK_ROOT}/platforms/${LATEST_PLATFORM}"
fi
PLATFORM_JAR="${PLATFORM_DIR}/android.jar"
FRAMEWORK_AIDL="${PLATFORM_DIR}/framework.aidl"

for bin in javac zip keytool; do
    if ! command -v "${bin}" >/dev/null 2>&1; then
        echo "Error: '${bin}' not found in PATH." >&2
        exit 1
    fi
done

for tool in aidl aapt2 d8 zipalign apksigner; do
    if [ ! -x "${BUILD_TOOLS}/${tool}" ]; then
        echo "Error: '${BUILD_TOOLS}/${tool}' not found." >&2
        exit 1
    fi
done

if [ ! -f "${PLATFORM_JAR}" ]; then
    echo "Error: '${PLATFORM_JAR}' not found." >&2
    exit 1
fi

rm -rf "${BUILD_DIR}"
mkdir -p "${BUILD_DIR}/gen" "${BUILD_DIR}/classes" "${BUILD_DIR}/dex" "$(dirname "${OUT_APK}")"

if [ -n "${KEYSTORE_PATH:-}" ]; then
    if [ ! -f "${KEYSTORE_PATH}" ]; then
        echo "Error: Keystore '${KEYSTORE_PATH}' not found." >&2
        exit 1
    fi
    if [ -z "${KEY_ALIAS:-}" ] || [ -z "${KEYSTORE_PASS:-}" ]; then
        echo "Error: KEY_ALIAS and KEYSTORE_PASS are required when using KEYSTORE_PATH." >&2
        exit 1
    fi
    KEY_PASS="${KEY_PASS:-${KEYSTORE_PASS}}"
    echo "Signing mode: release (${KEYSTORE_PATH}, alias: ${KEY_ALIAS})"
else
    KEYSTORE_PATH="${BUILD_DIR}/debug.keystore"
    KEY_ALIAS="androiddebugkey"
    KEYSTORE_PASS="android"
    KEY_PASS="android"
    echo "Signing mode: debug (temporary keystore at build/debug.keystore)"
    keytool -genkeypair \
        -keystore "${KEYSTORE_PATH}" \
        -alias "${KEY_ALIAS}" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -storepass "${KEYSTORE_PASS}" \
        -keypass "${KEY_PASS}" \
        -dname "CN=Android Debug, O=Android, C=US" \
        >/dev/null 2>&1
fi

if [ -d "${APP_DIR}/aidl" ]; then
    while IFS= read -r -d '' aidl_file; do
        "${BUILD_TOOLS}/aidl" \
            -p"${FRAMEWORK_AIDL}" \
            -I"${APP_DIR}/aidl" \
            -o"${BUILD_DIR}/gen" \
            "${aidl_file}"
    done < <(find "${APP_DIR}/aidl" -name '*.aidl' -print0)
fi

"${BUILD_TOOLS}/aapt2" compile \
    --dir "${APP_DIR}/res" \
    -o "${BUILD_DIR}/compiled_res.zip"

R8_BIN=""
for candidate in \
    "${SDK_ROOT}/cmdline-tools/latest/bin/r8" \
    "$(command -v r8 || true)"; do
    if [ -n "${candidate}" ] && [ -x "${candidate}" ]; then
        R8_BIN="${candidate}"
        break
    fi
done
if [ -z "${R8_BIN}" ]; then
    echo "Error: 'r8' not found. Install Android cmdline-tools or add r8 to PATH." >&2
    exit 1
fi

"${BUILD_TOOLS}/aapt2" link \
    -I "${PLATFORM_JAR}" \
    --manifest "${APP_DIR}/AndroidManifest.xml" \
    --java "${BUILD_DIR}/gen" \
    --proguard "${BUILD_DIR}/aapt_rules.pro" \
    --extra-packages com.cikuya.terminal:com.cikuya.terminal.emulatorview \
    -o "${BUILD_DIR}/base.apk" \
    "${BUILD_DIR}/compiled_res.zip"

JAVA_FILES=()
while IFS= read -r -d '' file; do
    JAVA_FILES+=("${file}")
done < <(find "${BUILD_DIR}/gen" "${APP_DIR}/src" -name '*.java' -print0)

javac \
    --release 8 \
    -encoding UTF-8 \
    -Xlint:-deprecation \
    -classpath "${PLATFORM_JAR}" \
    -d "${BUILD_DIR}/classes" \
    "${JAVA_FILES[@]}"

CLASS_FILES=()
while IFS= read -r -d '' file; do
    CLASS_FILES+=("${file}")
done < <(find "${BUILD_DIR}/classes" -name '*.class' -print0)

"${R8_BIN}" \
    --release \
    --min-api 21 \
    --lib "${PLATFORM_JAR}" \
    --pg-conf "${APP_DIR}/proguard-rules.pro" \
    --pg-conf "${BUILD_DIR}/aapt_rules.pro" \
    --pg-map-output "${BUILD_DIR}/mapping.txt" \
    --output "${BUILD_DIR}/dex" \
    "${CLASS_FILES[@]}"

cp "${BUILD_DIR}/base.apk" "${BUILD_DIR}/unaligned.apk"
(cd "${BUILD_DIR}/dex" && zip -q -u "${BUILD_DIR}/unaligned.apk" classes.dex)
if [ -d "${APP_DIR}/lib" ]; then
    (cd "${APP_DIR}" && zip -q -0 -r -u "${BUILD_DIR}/unaligned.apk" lib)
fi

"${BUILD_TOOLS}/zipalign" -f -P 16 4 "${BUILD_DIR}/unaligned.apk" "${BUILD_DIR}/aligned.apk"

export KEYSTORE_PASS KEY_PASS
"${BUILD_TOOLS}/apksigner" sign \
    --ks "${KEYSTORE_PATH}" \
    --ks-key-alias "${KEY_ALIAS}" \
    --ks-pass "env:KEYSTORE_PASS" \
    --key-pass "env:KEY_PASS" \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --out "${OUT_APK}" \
    "${BUILD_DIR}/aligned.apk"

"${BUILD_TOOLS}/apksigner" verify "${OUT_APK}" >/dev/null
"${BUILD_TOOLS}/zipalign" -c -P 16 4 "${OUT_APK}" >/dev/null
echo "Build complete: ${OUT_APK} (mapping: ${BUILD_DIR}/mapping.txt)"
