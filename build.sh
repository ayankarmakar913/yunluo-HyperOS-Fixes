#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD_DIR="$ROOT_DIR/build"
DIST_DIR="$ROOT_DIR/dist"
STAGE_DIR="$BUILD_DIR/module"
PREBUILT_DIR="$ROOT_DIR/prebuilt"

FRAMEWORK_RES="${FRAMEWORK_RES:-/system/framework/framework-res.apk}"
FRAMEWORK_EXT_RES="${FRAMEWORK_EXT_RES:-/system_ext/framework/framework-ext-res/framework-ext-res.apk}"

KEYSTORE_PATH="${KEYSTORE_PATH:-$BUILD_DIR/debug-overlay.keystore}"
KEYSTORE_ALIAS="${KEYSTORE_ALIAS:-yunluo-overlay}"
KEYSTORE_PASS="${KEYSTORE_PASS:-yunluo-overlay-local}"

VERSION="$(grep '^version=' "$ROOT_DIR/module/module.prop" | cut -d= -f2)"
OUT_ZIP="$DIST_DIR/Yunluo-HyperOS-Fixes-${VERSION}.zip"

for cmd in javac d8 zip sha256sum; do
    command -v "$cmd" >/dev/null 2>&1 || {
        echo "Missing required build tool: $cmd" >&2
        exit 1
    }
done

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/classes/stubs" "$BUILD_DIR/classes/fix" "$BUILD_DIR/classes/patcher" \
         "$BUILD_DIR/dex_fix" "$BUILD_DIR/dex_patcher" "$BUILD_DIR/res" \
         "$STAGE_DIR/bin" "$STAGE_DIR/system/product/overlay" "$STAGE_DIR/apk" "$DIST_DIR"

cp -a "$ROOT_DIR/module/." "$STAGE_DIR/"

# --- 1. Always build Vector XResources Fix DEX payloads from source ---
VXR_SRC="$ROOT_DIR/components/vector-xresources-fix/src"
echo "- Compiling Vector XResources Fix stubs..."
javac -source 11 -target 11 -d "$BUILD_DIR/classes/stubs" \
    "$VXR_SRC/stubs/android/util/Log.java" \
    "$VXR_SRC/stubs/de/robv/android/xposed/XC_MethodHook.java" \
    "$VXR_SRC/stubs/de/robv/android/xposed/XposedHelpers.java"

echo "- Compiling XResourcesCallbacksFix payload..."
javac -source 11 -target 11 -cp "$BUILD_DIR/classes/stubs" -d "$BUILD_DIR/classes/fix" \
    "$VXR_SRC/java/org/matrix/vector/fix/XResourcesCallbacksFix.java"

echo "- Compiling VectorDexPatcher..."
javac -source 11 -target 11 -d "$BUILD_DIR/classes/patcher" \
    "$VXR_SRC/java/org/matrix/vector/fix/VectorDexPatcher.java"

echo "- Building Dalvik bytecode payloads with d8..."
d8 --min-api 27 --output "$BUILD_DIR/dex_fix" \
    "$BUILD_DIR/classes/fix/org/matrix/vector/fix/XResourcesCallbacksFix.class"
d8 --min-api 27 --output "$BUILD_DIR/dex_patcher" \
    "$BUILD_DIR/classes/patcher"/org/matrix/vector/fix/*.class

cp "$BUILD_DIR/dex_fix/classes.dex" "$STAGE_DIR/bin/fix_payload.dex"
cp "$BUILD_DIR/dex_patcher/classes.dex" "$STAGE_DIR/bin/patcher.dex"

# --- 2. Bundle A2DP helper DEX & native ARM64 a2dp-core binary ---
if [ -f "$PREBUILT_DIR/bin/A2dpSinkHelper.dex" ]; then
    echo "- Bundling A2dpSinkHelper.dex from prebuilt/bin/..."
    cp -a "$PREBUILT_DIR/bin/A2dpSinkHelper.dex" "$STAGE_DIR/bin/A2dpSinkHelper.dex"
else
    echo "ERROR: missing prebuilt/bin/A2dpSinkHelper.dex" >&2
    exit 1
fi

A2DP_NATIVE_SRC="$ROOT_DIR/components/a2dp-sink/native/a2dp-core.c"
if command -v aarch64-linux-android-clang >/dev/null 2>&1 && [ -f "$A2DP_NATIVE_SRC" ]; then
    echo "- Compiling native ARM64 a2dp-core from source..."
    aarch64-linux-android-clang -O2 -std=c11 -Wall -Wextra -Werror -fPIE -pie \
        -Wl,-z,relro,-z,now \
        -o "$STAGE_DIR/bin/a2dp-core" "$A2DP_NATIVE_SRC"
    if command -v strip >/dev/null 2>&1; then
        strip --strip-all "$STAGE_DIR/bin/a2dp-core"
    elif command -v llvm-strip >/dev/null 2>&1; then
        llvm-strip --strip-all "$STAGE_DIR/bin/a2dp-core"
    fi
    chmod 0755 "$STAGE_DIR/bin/a2dp-core"
    cp -f "$STAGE_DIR/bin/a2dp-core" "$PREBUILT_DIR/bin/a2dp-core"
    chmod 0755 "$PREBUILT_DIR/bin/a2dp-core"
elif [ -f "$PREBUILT_DIR/bin/a2dp-core" ]; then
    echo "! aarch64-linux-android-clang unavailable; using prebuilt a2dp-core from prebuilt/bin/."
    cp -a "$PREBUILT_DIR/bin/a2dp-core" "$STAGE_DIR/bin/a2dp-core"
    chmod 0755 "$STAGE_DIR/bin/a2dp-core"
else
    echo "ERROR: Neither aarch64-linux-android-clang nor prebuilt/bin/a2dp-core is available." >&2
    exit 1
fi

# --- 3. Build 4 RRO overlay APKs (or fall back to prebuilt/) ---
build_overlay() {
    local name="$1"
    local use_ext="$2"
    local out_apk="$STAGE_DIR/system/product/overlay/${name}.apk"
    local unsigned_apk="$BUILD_DIR/${name}.unsigned.apk"
    local res_zip="$BUILD_DIR/res/${name}.zip"

    aapt2 compile --dir "$ROOT_DIR/overlays/${name}/res" -o "$res_zip"
    if [ "$use_ext" = "true" ]; then
        aapt2 link -I "$FRAMEWORK_RES" -I "$FRAMEWORK_EXT_RES" \
            --manifest "$ROOT_DIR/overlays/${name}/AndroidManifest.xml" \
            -o "$unsigned_apk" "$res_zip"
    else
        aapt2 link -I "$FRAMEWORK_RES" \
            --manifest "$ROOT_DIR/overlays/${name}/AndroidManifest.xml" \
            -o "$unsigned_apk" "$res_zip"
    fi

    apksigner sign --ks "$KEYSTORE_PATH" --ks-key-alias "$KEYSTORE_ALIAS" \
        --ks-pass "pass:$KEYSTORE_PASS" --key-pass "pass:$KEYSTORE_PASS" \
        --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
        --out "$out_apk" "$unsigned_apk"
    apksigner verify "$out_apk"
    rm -f "${out_apk}.idsig"
}

if [ -f "$FRAMEWORK_RES" ] && [ -f "$FRAMEWORK_EXT_RES" ] && command -v aapt2 >/dev/null 2>&1 && command -v apksigner >/dev/null 2>&1; then
    echo "- Framework APKs found; compiling all 4 RRO overlays from source..."
    if [ ! -f "$KEYSTORE_PATH" ]; then
        keytool -genkeypair -keystore "$KEYSTORE_PATH" -alias "$KEYSTORE_ALIAS" \
            -keyalg RSA -keysize 2048 -validity 10000 \
            -storepass "$KEYSTORE_PASS" -keypass "$KEYSTORE_PASS" \
            -dname "CN=YunluoOverlay, OU=Mod, O=Local, L=Local, ST=Local, C=US"
    fi

    build_overlay "CcmMiuiFrameworkResOverlay" "true"
    build_overlay "YunluoDisplayConfigOverlay" "false"
    build_overlay "ContextualSearchMiuiShortcutOverlay" "true"
    build_overlay "ContextualSearchFrameworkOverlay" "false"
elif [ -d "$PREBUILT_DIR/overlay" ]; then
    echo "! Framework APKs or aapt2/apksigner unavailable; using prebuilt RRO overlays from prebuilt/overlay/."
    cp -a "$PREBUILT_DIR/overlay/"*.apk "$STAGE_DIR/system/product/overlay/"
else
    echo "ERROR: Neither framework APKs ($FRAMEWORK_RES, $FRAMEWORK_EXT_RES) nor prebuilt/overlay/ are available." >&2
    exit 1
fi

# --- 4. Build single unified LSPosed APK (or fall back to prebuilt/) ---
UNI_DIR="$ROOT_DIR/components/unified-lsposed"
if [ -f "$FRAMEWORK_RES" ] && command -v aapt2 >/dev/null 2>&1 && command -v apksigner >/dev/null 2>&1; then
    echo "- Compiling unified YunluoHyperOSFixes.apk from source..."
    FRAMEWORK_RES="$FRAMEWORK_RES" sh "$UNI_DIR/build_apk.sh" "$STAGE_DIR/apk/YunluoHyperOSFixes.apk"
    mkdir -p "$PREBUILT_DIR/apk"
    cp -f "$STAGE_DIR/apk/YunluoHyperOSFixes.apk" "$PREBUILT_DIR/apk/YunluoHyperOSFixes.apk"
elif [ -f "$PREBUILT_DIR/apk/YunluoHyperOSFixes.apk" ]; then
    echo "! Framework APK unavailable; using prebuilt YunluoHyperOSFixes.apk from prebuilt/apk/."
    cp -a "$PREBUILT_DIR/apk/YunluoHyperOSFixes.apk" "$STAGE_DIR/apk/YunluoHyperOSFixes.apk"
else
    echo "ERROR: Neither $FRAMEWORK_RES nor prebuilt/apk/YunluoHyperOSFixes.apk is available." >&2
    exit 1
fi

# --- 5. Permissions & packaging ---
chmod 0755 "$STAGE_DIR/customize.sh" "$STAGE_DIR/post-fs-data.sh" \
           "$STAGE_DIR/service.sh" "$STAGE_DIR/action.sh" \
           "$STAGE_DIR/common.sh" "$STAGE_DIR/a2dp_action.sh" \
           "$STAGE_DIR/uninstall.sh" "$STAGE_DIR/bin/a2dp-core" \
           "$STAGE_DIR/META-INF/com/google/android/update-binary"
chmod 0644 "$STAGE_DIR/module.prop" \
           "$STAGE_DIR/META-INF/com/google/android/updater-script" \
           "$STAGE_DIR/bin/"*.dex \
           "$STAGE_DIR/apk/"*.apk \
           "$STAGE_DIR/system/product/overlay/"*.apk \
           "$STAGE_DIR/system/product/etc/displayconfig/"*.xml \
           "$STAGE_DIR/system/product/etc/permissions/"*.xml \
           "$STAGE_DIR/system/system_ext/etc/input/"*.json

rm -f "$OUT_ZIP"
(cd "$STAGE_DIR" && zip -r -9 "$OUT_ZIP" .)
(cd "$DIST_DIR" && sha256sum "$(basename "$OUT_ZIP")" > SHA256SUMS.txt)

echo "Built: $OUT_ZIP"
cat "$DIST_DIR/SHA256SUMS.txt"
