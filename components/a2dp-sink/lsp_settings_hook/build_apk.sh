#!/usr/bin/env sh
set -eu

DIR=$(cd "$(dirname "$0")" && pwd)
cd "$DIR"
BUILD="build"
rm -rf "$BUILD"
mkdir -p "$BUILD/stub_cls" "$BUILD/app_cls" "$BUILD/dex" "$BUILD/apk_in"

# 1. Compile compile-only stubs (never packaged into classes.dex)
find stubs -name '*.java' | sort > "$BUILD/stubs.list"
javac --release 11 -d "$BUILD/stub_cls" @"$BUILD/stubs.list"

# 2. Compile Xposed hook implementation against stubs only
find src -name '*.java' | sort > "$BUILD/src.list"
javac --release 11 -cp "$BUILD/stub_cls" -d "$BUILD/app_cls" @"$BUILD/src.list"

# 3. Convert only hook classes into classes.dex
find "$BUILD/app_cls" -name '*.class' | sort > "$BUILD/cls.list"
d8 --min-api 31 --output "$BUILD/dex" @"$BUILD/cls.list"

# 4. Compile & link Android resources, AndroidManifest, and assets/xposed_init
FW_RES=${ANDROID_FW_RES:-/system/framework/framework-res.apk}
aapt2 compile --dir res -o "$BUILD/res_compiled.zip"
aapt2 link \
    -o "$BUILD/unsigned.apk" \
    -I "$FW_RES" \
    --manifest AndroidManifest.xml \
    -A assets \
    --min-sdk-version 31 \
    --target-sdk-version 37 \
    "$BUILD/res_compiled.zip"

# 5. Add classes.dex (stored uncompressed for fast ART/Vector load)
cp "$BUILD/dex/classes.dex" "$BUILD/apk_in/classes.dex"
(cd "$BUILD/apk_in" && zip -0 "../unsigned.apk" classes.dex)

# 6. Sign APK (reuses persistent local release keystore outside git if provided)
KEYSTORE=${KEYSTORE_FILE:-"hook_release.p12"}
KS_PASS=${KEYSTORE_PASS:-a2dpsettingshook}
KEY_PASS=${KEY_PASS:-"$KS_PASS"}
KEY_ALIAS=${KEY_ALIAS:-a2dpsettingshook}

if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair \
        -storetype PKCS12 \
        -keystore "$KEYSTORE" \
        -storepass "$KS_PASS" \
        -keypass "$KEY_PASS" \
        -alias "$KEY_ALIAS" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 36500 \
        -dname "CN=A2dpSettingsHook,O=ayankarmakar913,C=IN" >/dev/null 2>&1
fi

OUT_APK=${OUT_APK:-"A2dpSettingsHook.apk"}
rm -f "$OUT_APK" "${OUT_APK}.idsig"
apksigner sign \
    --ks "$KEYSTORE" \
    --ks-type PKCS12 \
    --ks-pass "pass:$KS_PASS" \
    --key-pass "pass:$KEY_PASS" \
    --ks-key-alias "$KEY_ALIAS" \
    --out "$OUT_APK" \
    "$BUILD/unsigned.apk"

apksigner verify --print-certs "$OUT_APK"
echo "Built APK: $OUT_APK"
