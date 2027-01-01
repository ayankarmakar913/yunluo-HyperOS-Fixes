#!/system/bin/sh
MODDIR="${0%/*}"

# 1. Vector XResources Fix & CTS markers
rm -rf "$MODDIR/state"
rm -f "$MODDIR/.cts_settings_initialized"

# 2. A2DP Sink/Source cleanup (isolated subshell)
if [ -r "$MODDIR/a2dp_common.sh" ]; then
  (
    . "$MODDIR/a2dp_common.sh"
    stop_helper_daemon || true
    if bt_state_is ON; then
      run_helper focus-reset >/dev/null 2>&1 || true
      run_helper enforce-policy source >/dev/null 2>&1 || true
    fi
    disable_audio_focus_overlay || true
    umount_native_bt_patch || true
    set_source_props no_overlay || true
    if _rp=$(resetprop_bin 2>/dev/null); then
      "$_rp" persist.bluetooth.disable.mihc false 2>/dev/null || true
      "$_rp" --delete persist.bluetooth.opus.enabled 2>/dev/null || true
      "$_rp" --delete bluetooth.a2dp.source.aac_priority.config 2>/dev/null || true
    fi
    rm -f "$MODE_MARKER" "$CONCURRENT_MARKER" "$PREV_MODE_MARKER" "$AUTOPAIR_MARKER" "$WRAPPER_BIN" \
      /data/adb/a2dp_sink_yunluo.guard_locks \
      "$PATCHED_JNI" "${PATCHED_JNI}.tmp" "$PATCHED_META" \
      "$PATCHED_SRC_JNI" "${PATCHED_SRC_JNI}.tmp" "$PATCHED_SRC_META" \
      "$HELPER_DEX_TMP" "$HELPER_SINK_FLAG" "$HELPER_CONCURRENT_FLAG" "$HELPER_SOURCE_FLAG" \
      "$HELPER_AUTOPAIR_FLAG" "$HELPER_PID" "$HELPER_CONNECTED_FILE" \
      "$HELPER_LOG" "${HELPER_LOG}.tmp" \
      "$LOG_FILE" "${LOG_FILE}.tmp" 2>/dev/null || true

    _delete_global "$GLOBAL_MODE_KEY"
    _delete_global "$GLOBAL_SEARCHABLE_KEY"
    _delete_global "$GLOBAL_BUSY_KEY"
    _delete_global "$GLOBAL_CMD_KEY"
  ) || true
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
for _pkg in io.github.yunluo.hyperosfixes io.github.yunluo.btbigtile io.github.yunluo.snapshotblur com.ayankarmakar913.a2dpsettingshook; do
  /system/bin/pm uninstall "$_pkg" </dev/null >/dev/null 2>&1 || true
done
