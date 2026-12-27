#!/system/bin/sh
# Status display when tapping Action in KernelSU / Magisk Manager

MODDIR="${0%/*}"

echo "=== Yunluo HyperOS 4 Fixes ==="
grep -E '^(version|versionCode)=' "$MODDIR/module.prop" 2>/dev/null

echo ""
echo "--- Google Quick Share ---"
if pm has-feature cn.google.services 2>/dev/null; then
    echo "cn.google.services feature: PRESENT (check VFS/mount)"
else
    echo "cn.google.services feature: REMOVED (OK)"
fi

if dumpsys package com.google.android.gms 2>/dev/null | awk "/disabledComponents:/{flag=1;next}/enabledComponents:/{flag=0}flag" | grep -q "nearby.sharing.SharingTileService"; then
    echo "Quick Share Tile: DISABLED"
else
    echo "Quick Share Tile: ENABLED (OK)"
fi

echo ""
echo "--- AOSP Package Installer ---"
if pm path com.miui.packageinstaller >/dev/null 2>&1; then
    echo "HyperOS Installer: VISIBLE ($(pm path com.miui.packageinstaller 2>/dev/null | head -n1))"
else
    echo "HyperOS Installer: HIDDEN (OK)"
fi
if pm path com.android.packageinstaller >/dev/null 2>&1; then
    echo "AOSP Installer: ACTIVE"
else
    echo "AOSP Installer: NOT FOUND"
fi

echo ""
echo "--- Bluetooth Big Tile (LSPosed) ---"
if pm path io.github.yunluo.btbigtile >/dev/null 2>&1; then
    echo "APK: installed (enable in LSPosed -> com.android.systemui)"
else
    echo "APK: not installed"
fi

echo ""
echo "--- Vector XResources Fix ---"
if [ -r "$MODDIR/common.sh" ]; then
    . "$MODDIR/common.sh"
    vxr_init_paths "$MODDIR"

    if [ -f "$VXR_LIVE_DEX" ]; then
        echo "Vector DEX: present ($VXR_LIVE_DEX)"
    else
        echo "Vector DEX: not found"
    fi

    if vxr_is_mounted; then
        echo "Bind-Mount: ACTIVE"
    else
        echo "Bind-Mount: inactive"
    fi

    [ -r "$VXR_STATUS_FILE" ] && echo "State: $(cat "$VXR_STATUS_FILE")"
    [ -r "$VXR_DETAIL_FILE" ] && echo "Detail: $(cat "$VXR_DETAIL_FILE")"
fi
