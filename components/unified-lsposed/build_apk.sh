#!/usr/bin/env sh
set -eu

APP_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
REPO_DIR=$(CDPATH= cd -- "$APP_DIR/../.." && pwd)
OUT_APK="${1:-$REPO_DIR/prebuilt/apk/YunluoHyperOSFixes.apk}"
BUILD_DIR="$APP_DIR/.build"
KEYSTORE="$APP_DIR/keystore/yunluo_hyperos_fixes.p12"
KEY_ALIAS="yunluo_snapshot"
KEY_PASS="yunluo2026"
HD_DIR="$APP_DIR/hd_codecs"
PREBUILT_SO="$REPO_DIR/prebuilt/lib/arm64-v8a/libaptx_sink.so"

FRAMEWORK_RES="${FRAMEWORK_RES:-/system/framework/framework-res.apk}"
[ -f "$FRAMEWORK_RES" ] || {
    echo "ERROR: missing $FRAMEWORK_RES" >&2
    exit 1
}

for _tool in aapt2 javac d8 apksigner keytool; do
    command -v "$_tool" >/dev/null 2>&1 || {
        echo "ERROR: required tool '$_tool' not found in PATH" >&2
        exit 1
    }
done

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/res_flat" "$BUILD_DIR/gen" "$BUILD_DIR/stubs" \
         "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$BUILD_DIR/tools" \
         "$BUILD_DIR/native/obj" "$BUILD_DIR/native/lib" \
         "$(dirname -- "$KEYSTORE")" "$(dirname -- "$OUT_APK")"

if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -v \
        -keystore "$KEYSTORE" \
        -storetype PKCS12 \
        -storepass "$KEY_PASS" \
        -alias "$KEY_ALIAS" \
        -keypass "$KEY_PASS" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -dname "CN=Yunluo HyperOS Fixes, OU=HyperOS4, O=Yunluo, L=Device, S=Android, C=US" >/dev/null 2>&1
fi

LIB_SO="$BUILD_DIR/native/lib/libaptx_sink.so"
if command -v aarch64-linux-android-clang >/dev/null 2>&1 && command -v aarch64-linux-android-clang++ >/dev/null 2>&1 && [ -f "$HD_DIR/jni/aptx_sink_hook.cpp" ]; then
    echo "[1/7] Compiling HD A2DP Sink native library (libaptx_sink.so)..."
    CC="aarch64-linux-android-clang"
    CXX="aarch64-linux-android-clang++"
    OBJ="$BUILD_DIR/native/obj"

    # libopenaptx (GPLv3)
    "$CC" -O3 -std=c11 -fPIC -Wall -I"$HD_DIR/libopenaptx" -c \
        "$HD_DIR/libopenaptx/openaptx.c" -o "$OBJ/openaptx.o"

    # libldacdec
    for _src in bit_allocation bit_reader huffCodes imdct libldacdec spectrum utility; do
        "$CC" -O3 -std=gnu11 -fPIC -I"$HD_DIR/libldacdec" -c \
            "$HD_DIR/libldacdec/${_src}.c" -o "$OBJ/ldac_${_src}.o"
    done

    # lhdc_v5_dec (Apache-2.0, -fwrapv required for entropy decoder)
    for _src in lhdc_dec lhdc_kernels lhdc_tables; do
        "$CC" -O2 -std=gnu11 -fwrapv -fPIC -I"$HD_DIR/lhdc_v5_dec/decoder" -c \
            "$HD_DIR/lhdc_v5_dec/decoder/${_src}.c" -o "$OBJ/lhdc_${_src}.o"
    done

    # aptx_sink_hook.cpp (no STL / exceptions / RTTI -> pure bionic-only linkage)
    "$CXX" -O2 -std=c++17 -fno-exceptions -fno-rtti -fPIC -Wall -c \
        "$HD_DIR/jni/aptx_sink_hook.cpp" -o "$OBJ/aptx_sink_hook.o"

    # Pure bionic-only shared library with BIND_NOW (link with C driver so libc++_shared.so is NOT pulled in)
    "$CC" -shared -fPIC -Wl,-z,relro,-z,now -Wl,-soname,libaptx_sink.so \
        -o "$LIB_SO" "$OBJ"/*.o -llog -ldl -lm

    if command -v llvm-strip >/dev/null 2>&1; then
        llvm-strip --strip-all "$LIB_SO"
    elif command -v strip >/dev/null 2>&1; then
        strip --strip-all "$LIB_SO"
    fi

    mkdir -p "$(dirname -- "$PREBUILT_SO")"
    cp -f "$LIB_SO" "$PREBUILT_SO"
elif [ -f "$PREBUILT_SO" ]; then
    echo "[1/7] Using prebuilt libaptx_sink.so from prebuilt/lib/arm64-v8a/..."
    cp -f "$PREBUILT_SO" "$LIB_SO"
else
    echo "ERROR: Neither aarch64-linux-android-clang nor $PREBUILT_SO available." >&2
    exit 1
fi

echo "[2/7] Compiling unified LSPosed resources with aapt2..."
aapt2 compile --dir "$APP_DIR/res" -o "$BUILD_DIR/res_flat/res.zip"
aapt2 link \
    -o "$BUILD_DIR/base.apk" \
    --manifest "$APP_DIR/AndroidManifest.xml" \
    -I "$FRAMEWORK_RES" \
    --java "$BUILD_DIR/gen" \
    "$BUILD_DIR/res_flat/res.zip"

echo "[3/7] Compiling compileOnly stubs..."
# shellcheck disable=SC2046
javac --release 17 -d "$BUILD_DIR/stubs" $(find "$APP_DIR/src_stubs" -type f -name '*.java')

echo "[4/7] Compiling unified module sources..."
# shellcheck disable=SC2046
javac --release 17 -cp "$BUILD_DIR/stubs" -d "$BUILD_DIR/classes" \
    $(find "$APP_DIR/src" "$BUILD_DIR/gen" -type f -name '*.java')

echo "[5/7] Translating classes to DEX (excluding stubs)..."
# shellcheck disable=SC2046
d8 --min-api 34 --release --output "$BUILD_DIR/dex" \
    $(find "$BUILD_DIR/classes" -type f -name '*.class')

[ -f "$BUILD_DIR/dex/classes.dex" ] || {
    echo "ERROR: d8 did not produce classes.dex" >&2
    exit 1
}

echo "[6/7] Repacking and 4-byte aligning APK (with lib/arm64-v8a/libaptx_sink.so)..."
javac --release 17 -d "$BUILD_DIR/tools" "$APP_DIR/tools/ApkPacker.java"
java -cp "$BUILD_DIR/tools" ApkPacker \
    "$BUILD_DIR/base.apk" \
    "$BUILD_DIR/unaligned_signed_ready.apk" \
    "classes.dex" "$BUILD_DIR/dex/classes.dex" \
    "assets/xposed_init" "$APP_DIR/assets/xposed_init" \
    "lib/arm64-v8a/libaptx_sink.so" "$LIB_SO"

echo "[7/7] Signing APK..."
rm -f "$OUT_APK" "${OUT_APK}.idsig"
apksigner sign \
    --ks "$KEYSTORE" \
    --ks-type PKCS12 \
    --ks-pass "pass:$KEY_PASS" \
    --ks-key-alias "$KEY_ALIAS" \
    --key-pass "pass:$KEY_PASS" \
    --min-sdk-version 34 \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --v4-signing-enabled false \
    --out "$OUT_APK" \
    "$BUILD_DIR/unaligned_signed_ready.apk"

apksigner verify --verbose "$OUT_APK" >/dev/null
rm -rf "$BUILD_DIR"

echo "Built unified LSPosed APK: $OUT_APK"
