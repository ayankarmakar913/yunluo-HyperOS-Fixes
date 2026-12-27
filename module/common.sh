#!/system/bin/sh
# Shared runtime helpers for vector_xresources_fix (sourced by customize.sh, post-fs-data.sh, action.sh)

VXR_VECTOR_LIVE="/data/adb/modules/zygisk_vector"
VXR_VECTOR_UPDATE="/data/adb/modules_update/zygisk_vector"

vxr_init_paths() {
    VXR_MODDIR="$1"
    VXR_BIN_DIR="$VXR_MODDIR/bin"
    VXR_PATCHER_DEX="$VXR_BIN_DIR/patcher.dex"
    VXR_FIX_DEX="$VXR_BIN_DIR/fix_payload.dex"
    VXR_STATE_DIR="$VXR_MODDIR/state"
    VXR_CACHE_DEX="$VXR_STATE_DIR/patched_vector.dex"
    VXR_CAND_DEX="$VXR_STATE_DIR/candidate_vector.dex"
    VXR_HASH_FILE="$VXR_STATE_DIR/stock.sha256"
    VXR_STATUS_FILE="$VXR_STATE_DIR/status"
    VXR_DETAIL_FILE="$VXR_STATE_DIR/detail"
    VXR_LOG_FILE="$VXR_STATE_DIR/patch.log"
    VXR_LIVE_DEX="$VXR_VECTOR_LIVE/framework/vector.dex"
}

vxr_log() {
    mkdir -p "$VXR_STATE_DIR" 2>/dev/null
    if [ -f "$VXR_LOG_FILE" ] && [ "$(wc -l < "$VXR_LOG_FILE" 2>/dev/null || echo 0)" -gt 120 ]; then
        tail -n 60 "$VXR_LOG_FILE" > "${VXR_LOG_FILE}.tmp" 2>/dev/null && mv -f "${VXR_LOG_FILE}.tmp" "$VXR_LOG_FILE" 2>/dev/null || true
    fi
    printf '[%s] %s\n' "$(date '+%Y-%m-%d %H:%M:%S' 2>/dev/null || echo 'boot')" "$1" >> "$VXR_LOG_FILE"
}

vxr_set_state() {
    mkdir -p "$VXR_STATE_DIR" 2>/dev/null
    printf '%s\n' "$1" > "$VXR_STATUS_FILE"
    printf '%s\n' "$2" > "$VXR_DETAIL_FILE"
    vxr_log "$1: $2"
}

vxr_is_mounted() {
    grep -Fq " $VXR_LIVE_DEX " /proc/self/mountinfo 2>/dev/null || \
        grep -Fq " $VXR_LIVE_DEX " /proc/mounts 2>/dev/null
}

vxr_find_target_dex() {
    allow_update="${1:-false}"
    if [ "$allow_update" = "true" ] && [ -f "$VXR_VECTOR_UPDATE/framework/vector.dex" ]; then
        echo "$VXR_VECTOR_UPDATE/framework/vector.dex"
        return 0
    fi
    if [ -d "$VXR_VECTOR_LIVE" ] && [ ! -f "$VXR_VECTOR_LIVE/disable" ] && [ ! -f "$VXR_VECTOR_LIVE/remove" ] && [ -f "$VXR_LIVE_DEX" ]; then
        echo "$VXR_LIVE_DEX"
        return 0
    fi
    return 1
}

vxr_sha256() {
    sha256sum "$1" 2>/dev/null | while read -r h _; do printf '%s\n' "$h"; break; done
}

vxr_build_apex_bcp() {
    bcp=""
    for jar in \
        /apex/com.android.art/javalib/core-oj.jar \
        /apex/com.android.art/javalib/core-libart.jar \
        /apex/com.android.art/javalib/okhttp.jar \
        /apex/com.android.art/javalib/bouncycastle.jar \
        /apex/com.android.art/javalib/apache-xml.jar \
        /apex/com.android.i18n/javalib/core-icu4j.jar \
        /apex/com.android.conscrypt/javalib/conscrypt.jar
    do
        if [ -r "$jar" ]; then
            if [ -z "$bcp" ]; then
                bcp="$jar"
            else
                bcp="$bcp:$jar"
            fi
        fi
    done
    printf '%s\n' "$bcp"
}

vxr_load_bootclasspath_env() {
    if [ -n "$BOOTCLASSPATH" ]; then
        return 0
    fi
    if [ -r /data/system/environ/classpath ]; then
        while IFS= read -r line; do
            case "$line" in
                "export BOOTCLASSPATH "*)
                    val="${line#export BOOTCLASSPATH }"
                    export BOOTCLASSPATH="$val"
                    ;;
            esac
        done < /data/system/environ/classpath
    fi
}

vxr_invoke_patcher() {
    in_dex="$1"
    out_dex="$2"
    vm_tmp="$VXR_STATE_DIR/vm_tmp"
    rm -rf "$vm_tmp" && mkdir -p "$vm_tmp/dalvik-cache"

    bcp="$(vxr_build_apex_bcp)"
    vm_bin=""
    for candidate in /apex/com.android.art/bin/dalvikvm64 /apex/com.android.art/bin/dalvikvm32 /apex/com.android.art/bin/dalvikvm /system/bin/dalvikvm; do
        if [ -x "$candidate" ]; then
            vm_bin="$candidate"
            break
        fi
    done

    rc=127
    out_msg=""
    if [ -n "$vm_bin" ] && [ -n "$bcp" ]; then
        rc=0
        out_msg="$(ANDROID_ROOT="${ANDROID_ROOT:-/system}" \
            ANDROID_DATA="$vm_tmp" \
            ANDROID_ART_ROOT="${ANDROID_ART_ROOT:-/apex/com.android.art}" \
            ANDROID_I18N_ROOT="${ANDROID_I18N_ROOT:-/apex/com.android.i18n}" \
            ANDROID_TZDATA_ROOT="${ANDROID_TZDATA_ROOT:-/apex/com.android.tzdata}" \
            "$vm_bin" -Xbootclasspath:"$bcp" -Xnoimage-dex2oat \
            -cp "$VXR_PATCHER_DEX" org.matrix.vector.fix.VectorDexPatcher \
            "$in_dex" "$VXR_FIX_DEX" "$out_dex" 2>&1)" || rc=$?
    fi

    # Fallback to app_process for pre-APEX ROMs or if dalvikvm itself failed to launch
    if [ "$rc" -ne 0 ] && [ "$rc" -ne 2 ] && [ "$rc" -ne 3 ]; then
        ap_bin=""
        for candidate in /system/bin/app_process64 /system/bin/app_process; do
            if [ -x "$candidate" ]; then
                ap_bin="$candidate"
                break
            fi
        done
        if [ -n "$ap_bin" ]; then
            vxr_load_bootclasspath_env
            rc=0
            out_msg="$(ANDROID_ROOT="${ANDROID_ROOT:-/system}" \
                ANDROID_DATA="${ANDROID_DATA:-/data}" \
                "$ap_bin" -Djava.class.path="$VXR_PATCHER_DEX" /system/bin \
                org.matrix.vector.fix.VectorDexPatcher \
                "$in_dex" "$VXR_FIX_DEX" "$out_dex" 2>&1)" || rc=$?
        fi
    fi

    rm -rf "$vm_tmp"
    [ -n "$out_msg" ] && vxr_log "patcher(rc=$rc): $out_msg"
    VXR_LAST_MSG="$out_msg"
    return "$rc"
}

vxr_verify_dex() {
    cand="$1"
    [ -s "$cand" ] || return 1

    dd_bin=""
    for candidate in /apex/com.android.art/bin/dexdump /system/bin/dexdump /system/xbin/dexdump; do
        if [ -x "$candidate" ]; then
            dd_bin="$candidate"
            break
        fi
    done

    if [ -n "$dd_bin" ]; then
        dd_rc=0
        dd_out="$("$dd_bin" -c "$cand" 2>&1)" || dd_rc=$?
        if [ "$dd_rc" -ne 0 ]; then
            vxr_log "dexdump -c failed (rc=$dd_rc): $dd_out"
            return 1
        fi
    fi
    return 0
}

vxr_apply_dex_perms() {
    target="$1"
    chmod 0644 "$target" 2>/dev/null || true
    chown 0:0 "$target" 2>/dev/null || true
    chcon u:object_r:system_file:s0 "$target" 2>/dev/null || true
}

# Evaluates Vector's framework/vector.dex and caches a verified patched DEX if applicable.
# Args: $1 = allow_update ("true" during customize.sh flash, "false" at boot)
vxr_prepare_patch() {
    allow_update="${1:-false}"
    mkdir -p "$VXR_STATE_DIR" 2>/dev/null

    target_dex="$(vxr_find_target_dex "$allow_update")" || {
        rm -f "$VXR_CACHE_DEX" "$VXR_CAND_DEX" "$VXR_HASH_FILE"
        vxr_set_state "waiting_for_vector" "Vector module not installed or disabled"
        return 0
    }

    # During booted flash (customize.sh), don't evaluate the already bind-mounted overlay as stock
    if [ "$allow_update" = "true" ] && [ "$target_dex" = "$VXR_LIVE_DEX" ] && vxr_is_mounted; then
        rm -f "$VXR_HASH_FILE"
        vxr_set_state "pending_reboot" "Bind-mount currently active; stock Vector DEX will be evaluated on reboot"
        return 0
    fi

    if [ ! -r "$VXR_PATCHER_DEX" ] || [ ! -r "$VXR_FIX_DEX" ]; then
        rm -f "$VXR_CACHE_DEX" "$VXR_CAND_DEX"
        vxr_set_state "skipped_incompatible" "Missing patcher assets in module"
        return 0
    fi

    stock_hash="$(vxr_sha256 "$target_dex")"
    cached_hash=""
    [ -r "$VXR_HASH_FILE" ] && read -r cached_hash < "$VXR_HASH_FILE"
    prev_status=""
    [ -r "$VXR_STATUS_FILE" ] && read -r prev_status < "$VXR_STATUS_FILE"

    if [ -n "$stock_hash" ] && [ "$stock_hash" = "$cached_hash" ]; then
        if [ "$prev_status" = "active" ] && [ -s "$VXR_CACHE_DEX" ]; then
            vxr_apply_dex_perms "$VXR_CACHE_DEX"
            return 0
        fi
        case "$prev_status" in
            already_patched|skipped_incompatible|skipped_verify_failed)
                return 0
                ;;
        esac
    fi

    # Fresh evaluation needed (first boot or Vector updated)
    rm -f "$VXR_CACHE_DEX" "$VXR_CAND_DEX"
    VXR_LAST_MSG=""
    patch_rc=0
    vxr_invoke_patcher "$target_dex" "$VXR_CAND_DEX" || patch_rc=$?

    if [ "$patch_rc" -eq 0 ]; then
        if vxr_verify_dex "$VXR_CAND_DEX"; then
            mv -f "$VXR_CAND_DEX" "$VXR_CACHE_DEX"
            vxr_apply_dex_perms "$VXR_CACHE_DEX"
            printf '%s\n' "$stock_hash" > "$VXR_HASH_FILE"
            vxr_set_state "active" "Patched and verified vector.dex (sha256:${stock_hash%????????????????????????????????????????????????})"
        else
            rm -f "$VXR_CAND_DEX"
            printf '%s\n' "$stock_hash" > "$VXR_HASH_FILE"
            vxr_set_state "skipped_verify_failed" "Patched DEX failed dexdump verification; ignored safely"
        fi
    elif [ "$patch_rc" -eq 2 ]; then
        rm -f "$VXR_CAND_DEX"
        printf '%s\n' "$stock_hash" > "$VXR_HASH_FILE"
        vxr_set_state "already_patched" "Vector DEX already includes fix or upstream fix"
    elif [ "$patch_rc" -eq 3 ]; then
        rm -f "$VXR_CAND_DEX"
        [ -n "$stock_hash" ] && printf '%s\n' "$stock_hash" > "$VXR_HASH_FILE"
        detail="${VXR_LAST_MSG:-Incompatible or unsupported Vector DEX (rc=3)}"
        vxr_set_state "skipped_incompatible" "$detail"
    else
        rm -f "$VXR_CAND_DEX" "$VXR_HASH_FILE"
        detail="${VXR_LAST_MSG:-Runtime unavailable or error (rc=$patch_rc); will retry on next boot}"
        vxr_set_state "skipped_runtime_error" "$detail"
    fi
    return 0
}
