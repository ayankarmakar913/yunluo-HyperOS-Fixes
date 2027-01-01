#!/system/bin/sh
# Unified Action & status display (delegates A2DP control subcommands to a2dp_action.sh).

MODDIR="${0%/*}"

case "${1:-}" in
  on|enable|sink|off|disable|source|concurrent|both|dual|set-mode|searchable|autopair|discoverable|pair|restart|reload|reset|diag|debug|logs|toggle)
    if [ -x "$MODDIR/bin/a2dp-core" ]; then
      exec "$MODDIR/bin/a2dp-core" "$@"
    fi
    exec /system/bin/sh "$MODDIR/a2dp_action.sh" "$@"
    ;;
esac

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
echo "--- Unified LSPosed Module ---"
if pm path io.github.yunluo.hyperosfixes >/dev/null 2>&1; then
  echo "APK: installed (io.github.yunluo.hyperosfixes)"
  if [ -x /data/adb/lspd/cli ]; then
    echo "Scopes:"
    /data/adb/lspd/cli scope ls io.github.yunluo.hyperosfixes 2>/dev/null | tail -n +3 || true
  fi
else
  echo "APK: not installed"
fi
sb_line="$(dumpsys activity service com.android.systemui/.SystemUIService 2>/dev/null | grep -m1 'YunluoSnapshotBlur' | sed 's/^[[:space:]]*//')"
[ -n "$sb_line" ] && echo "SnapshotBlur: $sb_line"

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

echo ""
if [ -r "$MODDIR/a2dp_action.sh" ]; then
  /system/bin/sh "$MODDIR/a2dp_action.sh" status
fi
