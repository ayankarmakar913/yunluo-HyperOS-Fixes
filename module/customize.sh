#!/system/bin/sh
ui_print "- Installing Yunluo HyperOS 4 Fixes (v1.1.0)..."
ui_print "  * Backlight Fix: CcmMiuiFrameworkResOverlay + YunluoDisplayConfigOverlay + displayconfig XML"
ui_print "  * Circle to Search: ContextualSearch overlays + feature XML + miui_shortcut_config.json"
ui_print "  * Google Quick Share: removes cn.google.services feature & enables GMS Nearby Sharing"
ui_print "  * AOSP Package Installer: systemlessly hides com.miui.packageinstaller"
ui_print "  * Vector XResources Fix: non-destructive vector.dex bind-mount patcher"
ui_print "  * Bluetooth Big Tile: bundled LSPosed module APK (io.github.yunluo.btbigtile)"

set_perm_recursive "$MODPATH" 0 0 0755 0644 u:object_r:system_file:s0
set_perm_recursive "$MODPATH/system" 0 0 0755 0644 u:object_r:system_file:s0
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755 u:object_r:system_file:s0
set_perm "$MODPATH/service.sh" 0 0 0755 u:object_r:system_file:s0
set_perm "$MODPATH/action.sh" 0 0 0755 u:object_r:system_file:s0
set_perm "$MODPATH/common.sh" 0 0 0755 u:object_r:system_file:s0
set_perm "$MODPATH/uninstall.sh" 0 0 0755 u:object_r:system_file:s0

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

# 3. Install bundled Bluetooth Big Tile LSPosed APK (if present)
BT_APK="$MODPATH/apk/YunluoBtBigTile.apk"
if [ -f "$BT_APK" ]; then
  if command -v pm >/dev/null 2>&1 && pm install -r -d "$BT_APK" >/dev/null 2>&1; then
    ui_print "- Bluetooth Big Tile APK installed (enable in LSPosed -> scope: com.android.systemui)."
  else
    ui_print "- Bluetooth Big Tile APK queued (will auto-install on next boot)."
  fi
fi

# 4. Systemlessly hide HyperOS Package Installer (if stock Android/Google PackageInstaller exists)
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

# 5. Warn if old standalone modules are still installed
for old_id in yunluo_brightness_fix yunluo_hyperos4_cts vector_xresources_fix hyperos_aosp_packageinstaller; do
  if [ -d "/data/adb/modules/$old_id" ] && [ ! -f "/data/adb/modules/$old_id/remove" ]; then
    ui_print "! NOTE: Old standalone module '$old_id' is still installed; consider disabling/removing it to avoid duplication."
  fi
done
