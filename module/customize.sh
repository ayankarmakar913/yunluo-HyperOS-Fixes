#!/system/bin/sh
ui_print "- Installing Yunluo HyperOS 4 Fixes (v1.2.0)..."
ui_print "  * Backlight Fix: CcmMiuiFrameworkResOverlay + YunluoDisplayConfigOverlay + displayconfig XML"
ui_print "  * Circle to Search: ContextualSearch overlays + feature XML + miui_shortcut_config.json"
ui_print "  * Google Quick Share: removes cn.google.services feature & enables GMS Nearby Sharing"
ui_print "  * AOSP Package Installer: systemlessly hides com.miui.packageinstaller"
ui_print "  * Vector XResources Fix: non-destructive vector.dex bind-mount patcher"
ui_print "  * A2DP Sink/Source/Dual: libbluetooth_jni patcher + A2dpHelperMain daemon + wrapper CLI"
ui_print "  * Unified LSPosed APK (io.github.yunluo.hyperosfixes): BT Big Tile + Snapshot Blur v3.1.0 + A2DP Settings Hook"

set_perm_recursive "$MODPATH" 0 0 0755 0644 u:object_r:system_file:s0
set_perm_recursive "$MODPATH/system" 0 0 0755 0644 u:object_r:system_file:s0
for _sh in post-fs-data.sh service.sh action.sh common.sh a2dp_common.sh a2dp_action.sh uninstall.sh; do
  [ -f "$MODPATH/$_sh" ] && set_perm "$MODPATH/$_sh" 0 0 0755 u:object_r:system_file:s0
done

# 1. Precomputed hex-encoded JSON payload for Hybrid Mount:
# {"rules":{"yunluo_hyperos_fixes":{"default_mode":"vfs","paths":{}}}}
HM_VFS_PAYLOAD="7b2272756c6573223a7b2279756e6c756f5f68797065726f735f6669786573223a7b2264656661756c745f6d6f6465223a22766673222c227061746873223a7b7d7d7d7d"

configure_hybrid_mount_vfs() {
  hm_bin=""
  for hm_dir in /data/adb/modules_update/hybrid_mount /data/adb/modules/hybrid_mount; do
    if [ -x "$hm_dir/hybrid-mount" ] && [ ! -f "$hm_dir/disable" ] && [ ! -f "$hm_dir/remove" ]; then
      hm_bin="$hm_dir/hybrid-mount"
      break
    fi
  done

  has_yukizygisk=false
  for yz_dir in /data/adb/modules_update/yukizygisk /data/adb/modules/yukizygisk; do
    if [ -d "$yz_dir" ] && [ ! -f "$yz_dir/disable" ] && [ ! -f "$yz_dir/remove" ]; then
      has_yukizygisk=true
      break
    fi
  done

  if [ -n "$hm_bin" ]; then
    hm_state="$("$hm_bin" install-state 2>/dev/null | tr -d ' \n\r\t')"
    hm_cfg="$("$hm_bin" show-config 2>/dev/null | tr -d ' \n\r\t')"

    case "$hm_cfg" in
      *'"yunluo_hyperos_fixes":{"default_mode":"vfs"'*)
        ui_print "- Hybrid Mount: VFS mode already configured for yunluo_hyperos_fixes."
        return 0
        ;;
    esac

    case "$hm_state" in
      *'"vfs_supported":true'*)
        if [ -f /data/adb/hybrid-mount/config.toml ] && [ ! -f /data/adb/hybrid-mount/config.toml.bak ]; then
          cp -af /data/adb/hybrid-mount/config.toml /data/adb/hybrid-mount/config.toml.bak 2>/dev/null || true
        fi
        if "$hm_bin" save-config --payload "$HM_VFS_PAYLOAD" >/dev/null 2>&1; then
          ui_print "- Hybrid Mount: auto-configured yunluo_hyperos_fixes to VFS mode."
          ui_print "  (Prevents Play Store / GMS / WebView crashes with YukiZygisk)"
        else
          ui_print "! Hybrid Mount: failed to auto-set VFS mode; set yunluo_hyperos_fixes to VFS in Hybrid Mount WebUI."
        fi
        ;;
      *)
        if [ "$has_yukizygisk" = true ]; then
          ui_print "! WARNING: YukiZygisk detected, but Hybrid Mount reports VFS unsupported on this kernel."
          ui_print "! OverlayFS/Magic Mount on /product/overlay with YukiZygisk clean-mnt-ns can crash Play Store/GMS."
        else
          ui_print "- Hybrid Mount detected (VFS unavailable on this kernel; using default mount backend)."
        fi
        ;;
    esac
  elif [ "${KSU:-false}" = "true" ] || [ "${APATCH:-false}" = "true" ]; then
    if [ "$has_yukizygisk" = true ]; then
      ui_print "! WARNING: YukiZygisk detected without Hybrid Mount!"
      ui_print "! OverlayFS/Magic Mount on /product/overlay with YukiZygisk clean-mnt-ns can crash Play Store/GMS."
      ui_print "! Recommended: install Hybrid Mount as your metamodule (VFS mode is configured automatically)."
    fi
  fi
}

configure_hybrid_mount_vfs || true

# 2. Vector XResources Fix pre-cache
if [ -r "$MODPATH/common.sh" ]; then
  . "$MODPATH/common.sh"
  vxr_init_paths "$MODPATH"
  vxr_prepare_patch "true"

  cur_status="unknown"
  cur_detail=""
  [ -r "$VXR_STATUS_FILE" ] && read -r cur_status < "$VXR_STATUS_FILE"
  [ -r "$VXR_DETAIL_FILE" ] && IFS= read -r cur_detail < "$VXR_DETAIL_FILE"

  case "$cur_status" in
    active)
      ui_print "- Vector XResources Fix: pre-patched and verified cleanly."
      ;;
    already_patched)
      ui_print "- Vector XResources Fix: already patched ($cur_detail)."
      ;;
    waiting_for_vector)
      ui_print "- Vector XResources Fix: Vector not active yet; will auto-patch on boot."
      ;;
    pending_reboot)
      ui_print "- Vector XResources Fix: $cur_detail"
      ;;
    *)
      ui_print "! Vector XResources Fix skipped ($cur_status): $cur_detail"
      ;;
  esac
fi

# 3. Systemlessly hide HyperOS Package Installer (if stock Android/Google PackageInstaller exists)
AOSP_PKG=""
for candidate in \
  /system/priv-app/PackageInstaller/PackageInstaller.apk \
  /system_ext/priv-app/PackageInstaller/PackageInstaller.apk \
  /product/priv-app/PackageInstaller/PackageInstaller.apk \
  /product/priv-app/GooglePackageInstaller/GooglePackageInstaller.apk; do
  if [ -f "$candidate" ]; then
    AOSP_PKG="$candidate"
    break
  fi
done

if [ -n "$AOSP_PKG" ]; then
  ui_print "- AOSP Package Installer: verified stock installer at $AOSP_PKG"
  REPLACE_LIST=""
  add_replace() {
    target="$1"
    case " $REPLACE_LIST " in
      *" $target "*) return 0 ;;
    esac
    REPLACE_LIST="$REPLACE_LIST $target"
  }

  found_miui=false
  for base in /system /product /system_ext; do
    for sub in priv-app app; do
      for dir in "$base/$sub"/MIUIPackageInstaller* "$base/$sub"/MiuiPackageInstaller*; do
        [ -d "$dir" ] || continue
        found_miui=true
        case "$dir" in
          /system/*) mod_rel="$dir" ;;
          *) mod_rel="/system$dir" ;;
        esac
        ui_print "  * Hiding HyperOS installer: $dir"
        add_replace "$mod_rel"
        mkdir -p "$MODPATH$mod_rel"
        touch "$MODPATH$mod_rel/.replace"
      done
    done
  done

  if [ "$found_miui" = true ] && [ ! -d /product/priv-app/MIUIPackageInstallerVariants ]; then
    rm -rf "$MODPATH/system/product/priv-app/MIUIPackageInstallerVariants" 2>/dev/null || true
  elif [ "$found_miui" = false ]; then
    add_replace "/system/product/priv-app/MIUIPackageInstallerVariants"
    mkdir -p "$MODPATH/system/product/priv-app/MIUIPackageInstallerVariants"
    touch "$MODPATH/system/product/priv-app/MIUIPackageInstallerVariants/.replace"
  fi

  REPLACE="$REPLACE_LIST"

  for d in /data/app/*/com.miui.packageinstaller-* /data/app/com.miui.packageinstaller-*; do
    if [ -d "$d" ]; then
      ui_print "  * Found updated com.miui.packageinstaller in /data/app; service.sh will clean it up after reboot."
      break
    fi
  done
else
  ui_print "! AOSP Package Installer: stock installer APK not found; skipping MIUI installer hiding to keep APK installs working."
  rm -rf "$MODPATH/system/product/priv-app/MIUIPackageInstallerVariants" 2>/dev/null || true
fi

# 4. A2DP Sink/Source fresh-install default & CLI wrapper
A2DP_MODE_MARKER=/data/adb/a2dp_sink_yunluo.disabled
A2DP_CONCURRENT_MARKER=/data/adb/a2dp_sink_yunluo.concurrent
A2DP_PREV_MARKER=/data/adb/a2dp_sink_yunluo.prev_mode
A2DP_AUTOPAIR_MARKER=/data/adb/a2dp_sink_yunluo.autopair
A2DP_OLD_MOD=/data/adb/modules/a2dp_sink_yunluo

if [ -f /apex/com.android.bt/lib64/libbluetooth_jni.so ]; then
  if grep -qFa "return as codec_config is null" /apex/com.android.bt/lib64/libbluetooth_jni.so 2>/dev/null; then
    ui_print "- A2DP: native codec_config guard detected (auto-patch enabled on Sink/Dual)."
  else
    ui_print "- A2DP: native codec_config guard absent (no native patch required)."
  fi
fi

if [ ! -f "$A2DP_MODE_MARKER" ] && [ ! -f "$A2DP_CONCURRENT_MARKER" ] && [ ! -d "$A2DP_OLD_MOD" ]; then
  mkdir -p /data/adb 2>/dev/null || true
  rm -f "$A2DP_CONCURRENT_MARKER" "$A2DP_PREV_MARKER" "$A2DP_AUTOPAIR_MARKER" 2>/dev/null || true
  : > "$A2DP_MODE_MARKER"
  ui_print "- A2DP fresh install: default mode set to Output (Always discoverable: OFF)."
else
  ui_print "- A2DP upgrade detected: preserving existing mode & Always discoverable markers."
fi

mkdir -p /data/adb 2>/dev/null || true
cat <<'EOF' > /data/adb/a2dp-sink-yunluo
#!/system/bin/sh
if [ -f /data/adb/modules/yunluo_hyperos_fixes/update ] && [ -f /data/adb/modules_update/yunluo_hyperos_fixes/a2dp_action.sh ]; then
    exec /system/bin/sh /data/adb/modules_update/yunluo_hyperos_fixes/a2dp_action.sh "$@"
elif [ -f /data/adb/modules/yunluo_hyperos_fixes/a2dp_action.sh ]; then
    exec /system/bin/sh /data/adb/modules/yunluo_hyperos_fixes/a2dp_action.sh "$@"
elif [ -f /data/adb/modules_update/yunluo_hyperos_fixes/a2dp_action.sh ]; then
    exec /system/bin/sh /data/adb/modules_update/yunluo_hyperos_fixes/a2dp_action.sh "$@"
fi
echo "yunluo_hyperos_fixes A2DP handler not found." >&2
exit 1
EOF
chmod 0755 /data/adb/a2dp-sink-yunluo 2>/dev/null || true
ui_print "- A2DP CLI wrapper updated: /data/adb/a2dp-sink-yunluo"

# 5. Clean up legacy Snapshot Blur v2.x properties, setting, and wrapper/state files
cleanup_legacy_snapshot_blur() {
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
  if [ -x /system/bin/settings ]; then
    /system/bin/settings delete secure yunluo_qs_live_blur </dev/null >/dev/null 2>&1 || true
  fi
  rm -rf /data/adb/yunluo-snapshot-blur /data/adb/yunluo_snapshot_blur 2>/dev/null || true
}
cleanup_legacy_snapshot_blur || true

# 6. Install single unified LSPosed APK (BT Big Tile + Snapshot Blur v3.1.0 + A2DP Settings Hook)
if [ -f "$MODPATH/apk/YunluoHyperOSFixes.apk" ] && [ -r "$MODPATH/a2dp_common.sh" ]; then
  if ( MODDIR="$MODPATH"; . "$MODPATH/a2dp_common.sh"; ensure_hook_apk "$MODPATH" ); then
    ui_print "- Unified LSPosed APK installed (io.github.yunluo.hyperosfixes v1.2.0)."
    if [ -x /data/adb/lspd/cli ]; then
      ui_print "  * Auto-enabled in Vector/LSPosed CLI with scope: com.android.systemui/0, com.android.settings/0"
    else
      ui_print "  * Enable 'Yunluo HyperOS 4 Fixes' in LSPosed/Vector with scope:"
      ui_print "    System UI (com.android.systemui) + Settings (com.android.settings), then reboot once."
    fi
  else
    ui_print "- Unified LSPosed APK queued (will auto-install & enable on next boot)."
  fi
fi

# 7. Warn if old standalone Magisk modules are still installed
for old_id in yunluo_brightness_fix yunluo_hyperos4_cts vector_xresources_fix hyperos_aosp_packageinstaller a2dp_sink_yunluo yunluo_hyperos4_snapshot_blur; do
  if [ -d "/data/adb/modules/$old_id" ] && [ ! -f "/data/adb/modules/$old_id/remove" ]; then
    ui_print "! NOTE: Old standalone module '$old_id' is still installed; remove it to avoid conflicts."
  fi
done
