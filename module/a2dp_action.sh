#!/system/bin/sh
# Thin POSIX entrypoint delegating all A2DP actions to native ARM64 bin/a2dp-core.

case "$0" in
    */*) MODDIR=${0%/*} ;;
    *) MODDIR=. ;;
esac
MODDIR=$(cd "$MODDIR" 2>/dev/null && pwd) || MODDIR=/data/adb/modules/yunluo_hyperos_fixes
export MODDIR

if [ -x "$MODDIR/bin/a2dp-core" ]; then
    exec "$MODDIR/bin/a2dp-core" "$@"
fi
echo "a2dp-core binary not found in $MODDIR/bin" >&2
exit 1
