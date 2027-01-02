#!/system/bin/sh
MODDIR="${0%/*}"

# 1. Vector XResources Fix & CTS markers
rm -rf "$MODDIR/state"
rm -f "$MODDIR/.cts_settings_initialized"

# 2. A2DP Sink/Source cleanup (native ARM64 core)
if [ -x "$MODDIR/bin/a2dp-core" ]; then
  MODDIR="$MODDIR" "$MODDIR/bin/a2dp-core" uninstall || true
fi

# 3. Clean up legacy Snapshot Blur v2.x props, setting, and wrapper/state files
_rp=""
for _p in resetprop /data/adb/ksu/bin/resetprop /data/adb/ap/bin/resetprop /data/adb/magisk/resetprop /debug_ramdisk/resetprop; do
  if command -v "$_p" >/dev/null 2>&1 || [ -x "$_p" ]; then
    _rp="$_p"
    break
  fi
done
if [ -n "$_rp" ]; then
  for _k in \
    debug.sysui.screenshot_blur \
    debug.sysui.screenshot_blur.policy \
    debug.sysui.screenshot_blur.scale \
    debug.sysui.screenshot_blur.ratio \
    debug.sysui.screenshot_blur.capture_in_bg \
    debug.sysui.screenshot_blur.engine \
    debug.sysui.screenshot_blur.qs_live \
    debug.yunluo.snapshot_blur.policy \
    debug.yunluo.snapshot_blur.scale \
    debug.yunluo.snapshot_blur.ratio \
    debug.yunluo.snapshot_blur.capture_in_bg \
    debug.yunluo.snapshot_blur.engine \
    debug.yunluo.snapshot_blur.qs_live \
    debug.yunluo.snapshot_blur.dim \
    debug.yunluo.snapshot_blur.sat \
    debug.yunluo.snapshot_blur.bright \
    debug.yunluo.snapshot_blur.contrast; do
    "$_rp" --delete "$_k" >/dev/null 2>&1 || true
  done
fi
/system/bin/settings delete secure yunluo_qs_live_blur </dev/null >/dev/null 2>&1 || true
rm -rf /data/adb/yunluo-snapshot-blur /data/adb/yunluo_snapshot_blur 2>/dev/null || true

# 4. Uninstall unified LSPosed APK (and any legacy standalone APKs)
for _pkg in io.github.yunluo.hyperosfixes io.github.yunluo.btbigtile io.github.yunluo.snapshotblur com.ayankarmakar913.a2dpsettingshook io.github.yunluo.aptxsinkexp; do
  /system/bin/pm uninstall "$_pkg" </dev/null >/dev/null 2>&1 || true
done
