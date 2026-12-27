#!/system/bin/sh
MODDIR="${0%/*}"
rm -rf "$MODDIR/state"
rm -f "$MODDIR/.cts_settings_initialized"
