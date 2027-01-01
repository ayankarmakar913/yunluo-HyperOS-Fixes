#!/system/bin/sh
# Runs after KernelSU/Magisk applies module updates and synchronously before Zygote/service.sh.

MODDIR="${0%/*}"

# 1. Vector XResources Fix bind-mount
if [ -r "$MODDIR/common.sh" ]; then
    . "$MODDIR/common.sh"
    vxr_init_paths "$MODDIR"
    vxr_prepare_patch "false"

    cur_status=""
    [ -r "$VXR_STATUS_FILE" ] && read -r cur_status < "$VXR_STATUS_FILE"

    if [ "$cur_status" = "active" ] && [ -s "$VXR_CACHE_DEX" ] && [ -f "$VXR_LIVE_DEX" ]; then
        if ! vxr_is_mounted; then
            vxr_apply_dex_perms "$VXR_CACHE_DEX"
            if mount --bind "$VXR_CACHE_DEX" "$VXR_LIVE_DEX" 2>/dev/null; then
                vxr_log "Bind-mounted patched vector.dex over $VXR_LIVE_DEX"
            else
                vxr_set_state "skipped_incompatible" "mount --bind failed on $VXR_LIVE_DEX"
            fi
        fi
    fi
fi

# 2. A2DP Sink/Source saved role properties (native C core before system_server & BT start)
if [ -x "$MODDIR/bin/a2dp-core" ]; then
    MODDIR="$MODDIR" "$MODDIR/bin/a2dp-core" post-fs-data
fi

exit 0
