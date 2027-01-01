#!/system/bin/sh
MODDIR="${0%/*}"
GSA_PKG="com.google.android.googlequicksearchbox"
GSA_VIS="com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService"
XIAOAI_VIS="com.miui.voiceassist/com.xiaomi.voiceassistant.AssistInteractionService"
GMS_PKG="com.google.android.gms"

wait_for_boot_and_unlock() {
  count=0
  while true; do
    boot="$(getprop sys.boot_completed 2>/dev/null | tr -d '\r\n')"
    ce="$(getprop sys.user.0.ce_available 2>/dev/null | tr -d '\r\n')"
    if [ "$boot" = "1" ] && [ "$ce" = "true" ] && settings get secure navigation_mode >/dev/null 2>&1; then
      return 0
    fi
    if [ "$count" -lt 150 ]; then
      sleep 2
      count=$((count + 1))
    else
      sleep 5
    fi
  done
}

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
  settings delete secure yunluo_qs_live_blur >/dev/null 2>&1 || true
  rm -rf /data/adb/yunluo-snapshot-blur /data/adb/yunluo_snapshot_blur 2>/dev/null || true
}

init_cts_settings_once() {
  marker="$MODDIR/.cts_settings_initialized"
  [ -f "$marker" ] && return 0

  nav_lp="$(settings get secure NavLongPress 2>/dev/null | tr -d '\r\n')"
  case "$nav_lp" in
    ""|"null"|"none"|"VoiceAssistantScreenRecognizer")
      settings put secure NavLongPress launch_google_search >/dev/null 2>&1
      ;;
  esac

  all_ep="$(settings get secure search_all_entrypoints_enabled 2>/dev/null | tr -d '\r\n')"
  case "$all_ep" in
    ""|"null"|"0")
      settings put secure search_all_entrypoints_enabled 1 >/dev/null 2>&1
      ;;
  esac

  home_lp="$(settings get system long_press_home_key 2>/dev/null | tr -d '\r\n')"
  case "$home_lp" in
    ""|"null"|"none"|"launch_xiaoai_screen_identification"|"launch_voice_assistant")
      settings put system long_press_home_key launch_google_search >/dev/null 2>&1
      ;;
  esac

  home_no_ui="$(settings get system long_press_home_key_no_ui 2>/dev/null | tr -d '\r\n')"
  case "$home_no_ui" in
    ""|"null"|"none")
      settings put system long_press_home_key_no_ui launch_google_search >/dev/null 2>&1
      ;;
  esac

  touch "$marker" 2>/dev/null || true
}

sync_voice_interaction_service() {
  assistant_role="$(cmd role get-role-holders android.app.role.ASSISTANT 2>/dev/null | tr -d '\r\n ')"
  [ "$assistant_role" = "$GSA_PKG" ] || return 0

  vis="$(settings get secure voice_interaction_service 2>/dev/null | tr -d '\r\n')"
  case "$vis" in
    ""|"null"|"$XIAOAI_VIS")
      settings put secure voice_interaction_service "$GSA_VIS" >/dev/null 2>&1
      ;;
  esac

  assist="$(settings get secure assistant 2>/dev/null | tr -d '\r\n')"
  case "$assist" in
    ""|"null"|"$XIAOAI_VIS")
      settings put secure assistant "$GSA_VIS" >/dev/null 2>&1
      ;;
  esac
}

exempt_gsa_from_freezer() {
  assistant_role="$(cmd role get-role-holders android.app.role.ASSISTANT 2>/dev/null | tr -d '\r\n ')"
  [ "$assistant_role" = "$GSA_PKG" ] || return 0
  pm path "$GSA_PKG" >/dev/null 2>&1 || return 0

  if ! dumpsys deviceidle whitelist 2>/dev/null | grep -q ",$GSA_PKG,"; then
    dumpsys deviceidle whitelist "+$GSA_PKG" >/dev/null 2>&1 || true
  fi

  bucket="$(am get-standby-bucket "$GSA_PKG" 2>/dev/null | tr -d '\r\n ')"
  if [ -n "$bucket" ] && [ "$bucket" -gt 10 ] 2>/dev/null; then
    am set-standby-bucket "$GSA_PKG" active >/dev/null 2>&1 || true
  fi

  appops set "$GSA_PKG" RUN_IN_BACKGROUND allow >/dev/null 2>&1 || true
  appops set "$GSA_PKG" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true

  case "$(appops get "$GSA_PKG" 10008 2>/dev/null)" in
    *"10008): allow"*)
      ;;
    *)
      appops set "$GSA_PKG" 10008 allow >/dev/null 2>&1 || true
      ;;
  esac

  pk_row="$(content query --uri content://com.miui.powerkeeper.configure/userTable --where "pkgName='$GSA_PKG'" 2>/dev/null | tr -d '\r\n')"
  case "$pk_row" in
    *"bgControl=noRestrict"*)
      ;;
    *"pkgName=$GSA_PKG"*)
      content update --uri content://com.miui.powerkeeper.configure/userTable \
        --where "pkgName='$GSA_PKG'" --bind bgControl:s:noRestrict >/dev/null 2>&1 || true
      ;;
    *)
      content insert --uri content://com.miui.powerkeeper.configure/userTable \
        --bind userId:i:0 --bind "pkgName:s:$GSA_PKG" --bind bgControl:s:noRestrict >/dev/null 2>&1 || true
      ;;
  esac

  gsa_uid="$(pm list packages -U "$GSA_PKG" 2>/dev/null | sed -n 's/.*uid:\([0-9]*\).*/\1/p')"
  if [ -n "$gsa_uid" ]; then
    if grep -qs '^1$' "/sys/fs/cgroup/apps/uid_${gsa_uid}"/pid_*/cgroup.freeze 2>/dev/null; then
      cmd greezer thuid "$gsa_uid" 1000 >/dev/null 2>&1 || true
    fi
  fi
}

enable_quick_share_components() {
  pm path "$GMS_PKG" >/dev/null 2>&1 || return 0

  for comp in \
    ".nearby.sharing.ReceiveSurfaceService" \
    ".nearby.sharing.DirectShareService" \
    ".nearby.sharing.SharingSliceProvider" \
    ".nearby.sharing.SharingTileService" \
    ".nearby.sharing.SharingSyncService" \
    ".nearby.sharing.NotificationActionActivity" \
    ".nearby.sharing.GcmBroadcastReceiver" \
    ".nearby.sharing.main.MainActivity" \
    ".nearby.sharing.main.SettingsMainActivity" \
    ".nearby.sharing.receive.ReceiveActivity" \
    ".nearby.sharing.migration.TransparentTrampolineActivity" \
    ".nearby.sharing.RemoteCopyShareSheetActivity" \
    ".nearby.sharing.suw2.SetupWizardActivity"
  do
    pm enable --user 0 "${GMS_PKG}/${comp}" >/dev/null 2>&1 || true
  done
}

sync_aosp_package_installer() {
  if [ ! -f /system/priv-app/PackageInstaller/PackageInstaller.apk ] && \
     ! pm list packages -u 2>/dev/null | grep -qx 'package:com\.android\.packageinstaller'; then
    return 0
  fi

  users="$(cmd user list 2>/dev/null | sed -n 's/.*UserInfo{\([0-9][0-9]*\):.*/\1/p')"
  [ -n "$users" ] || users="0"

  for u in $users; do
    cmd package install-existing --user "$u" com.android.packageinstaller >/dev/null 2>&1 || true
    pm enable --user "$u" com.android.packageinstaller >/dev/null 2>&1 || true
  done

  pm path com.android.packageinstaller >/dev/null 2>&1 || return 0

  cmd package clear-package-preferred-activities com.miui.packageinstaller >/dev/null 2>&1 || true
  miui_path="$(pm path com.miui.packageinstaller 2>/dev/null || true)"
  if [ -n "$miui_path" ]; then
    case "$miui_path" in
      package:/product/*|package:/system/*|package:/system_ext/*)
        ;;
      *)
        pm uninstall com.miui.packageinstaller >/dev/null 2>&1 || true
        if pm path com.miui.packageinstaller >/dev/null 2>&1; then
          for u in $users; do
            pm uninstall --user "$u" com.miui.packageinstaller >/dev/null 2>&1 || true
            pm disable-user --user "$u" com.miui.packageinstaller >/dev/null 2>&1 || true
          done
        fi
        ;;
    esac
  fi
}

ensure_unified_lsposed_apk() {
  [ -x "$MODDIR/bin/a2dp-core" ] || return 0
  MODDIR="$MODDIR" "$MODDIR/bin/a2dp-core" ensure-hook-apk "$MODDIR" || true
}

# Early A2DP native patch + daemon + wrapper via native ARM64 core (runs ASAP once apexd mounts /apex/com.android.bt)
a2dp_service_main() {
  [ -x "$MODDIR/bin/a2dp-core" ] || return 0
  MODDIR="$MODDIR" "$MODDIR/bin/a2dp-core" service
}

main() {
  wait_for_boot_and_unlock || return 1
  sleep 5
  cleanup_legacy_snapshot_blur
  init_cts_settings_once
  ensure_unified_lsposed_apk
  sync_aosp_package_installer
  enable_quick_share_components
  exempt_gsa_from_freezer
  sync_voice_interaction_service
  sleep 10
  exempt_gsa_from_freezer
  sync_voice_interaction_service
  sleep 15
  exempt_gsa_from_freezer
  sync_voice_interaction_service
}

( a2dp_service_main ) >/dev/null 2>&1 &
( main ) >/dev/null 2>&1 &
