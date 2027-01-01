package io.github.yunluo.a2dpsinkmultisource;

import android.os.Handler;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Experimental multi-source A2DP Sink active-device & audio-focus switcher for
 * HyperOS 4 / Android 17 (generic for 2..N connected sources, e.g. Max = 5).
 *
 * Clean no-op whenever A2dpSinkService is inactive (Output mode).
 */
public final class A2dpSinkMultiSourceHook implements IXposedHookLoadPackage {
    private static final String TAG = "[A2dpMultiSource] ";
    private static final String TARGET_PKG = "com.android.bluetooth";

    private static final String CLS_SINK_SVC = "com.android.bluetooth.a2dpsink.A2dpSinkService";
    private static final String CLS_AVRCP_SVC = "com.android.bluetooth.avrcpcontroller.AvrcpControllerService";

    private static final int AUDIO_STATE_REMOTE_SUSPEND = 0;
    private static final int AUDIO_STATE_STOPPED = 1;
    private static final int AUDIO_STATE_STARTED = 2;

    private static final int CONN_STATE_DISCONNECTED = 0;

    private static final int PLAYBACK_STATE_NONE = 0;
    private static final int PLAYBACK_STATE_STOPPED = 1;
    private static final int PLAYBACK_STATE_PAUSED = 2;
    private static final int PLAYBACK_STATE_PLAYING = 3;

    private static final int STATE_FOCUS_GRANTED = 1;

    private static final Object sStateLock = new Object();
    // Insertion-ordered by most recent AUDIO_STATE_STARTED (last entry = newest starter).
    private static final LinkedHashMap<String, Object> sStreamingDevices = new LinkedHashMap<>();
    private static final Set<String> sAvrcpPlayingAddrs = new LinkedHashSet<>();

    private static volatile Object sSinkService;
    private static volatile Object sAvrcpService;

    private static final ThreadLocal<Boolean> sAllowSetActive = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> sInAvrcpConnect = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> sInAvrcpRemoveSm = new ThreadLocal<>();
    private static final ThreadLocal<Object> sRemovingDevice = new ThreadLocal<>();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        ClassLoader cl = lpparam.classLoader;
        Class<?> sinkCls = XposedHelpers.findClassIfExists(CLS_SINK_SVC, cl);
        Class<?> avrcpCls = XposedHelpers.findClassIfExists(CLS_AVRCP_SVC, cl);
        if (sinkCls == null || avrcpCls == null) {
            XposedBridge.log(TAG + "A2dpSinkService or AvrcpControllerService not found; skipping.");
            return;
        }
        Class<?> btDevCls = XposedHelpers.findClassIfExists("android.bluetooth.BluetoothDevice", cl);
        Class<?> avrcpSmCls = XposedHelpers.findClassIfExists(
                "com.android.bluetooth.avrcpcontroller.AvrcpControllerStateMachine", cl);
        Class<?> avrcpNiCls = XposedHelpers.findClassIfExists(
                "com.android.bluetooth.avrcpcontroller.AvrcpControllerNativeInterface", cl);
        if (btDevCls == null) {
            XposedBridge.log(TAG + "BluetoothDevice class not found; skipping.");
            return;
        }

        hookSinkAudioState(sinkCls, btDevCls);
        hookSinkConnectionState(sinkCls, btDevCls);
        hookSinkCleanup(sinkCls);
        hookAvrcpSetActiveDevice(avrcpCls, btDevCls);
        hookAvrcpConnectionState(avrcpCls, btDevCls);
        hookAvrcpPlaybackStatus(avrcpCls, btDevCls);
        if (avrcpSmCls != null) {
            hookAvrcpRemoveStateMachine(avrcpCls, avrcpSmCls);
        }
        if (avrcpNiCls != null) {
            hookAvrcpPassThrough(avrcpNiCls);
        }

        XposedBridge.log(TAG + "hooks installed in " + TARGET_PKG);
    }

    private static void hookSinkAudioState(Class<?> sinkCls, Class<?> btDevCls) {
        XposedHelpers.findAndHookMethod(sinkCls, "onAudioStateChangedFromNative",
                btDevCls, int.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Object sinkSvc = param.thisObject;
                        if (sinkSvc == null || !isSinkActive(sinkSvc)) {
                            return;
                        }
                        sSinkService = sinkSvc;
                        Object device = param.args[0];
                        int state = ((Integer) param.args[1]).intValue();
                        if (device == null) {
                            return;
                        }
                        String addr = addrOf(device);
                        if (addr.isEmpty()) {
                            return;
                        }
                        Object avrcpSvc = resolveAvrcpService(sinkSvc);

                        if (state == AUDIO_STATE_STARTED) {
                            boolean shouldSwitch;
                            Object active;
                            synchronized (sStateLock) {
                                // Refresh order so the newest starter sits at the tail.
                                sStreamingDevices.remove(addr);
                                sStreamingDevices.put(addr, device);
                                active = getActiveDevice(sinkSvc);
                                if (active == null) {
                                    shouldSwitch = true;
                                } else if (sameDevice(active, device)) {
                                    shouldSwitch = false;
                                } else {
                                    String activeAddr = addrOf(active);
                                    boolean activeStreaming = sStreamingDevices.containsKey(activeAddr);
                                    // Native btif_a2dp_sink_restart_session breaks RX decoding (no enqueue_buf)
                                    // if we switch active device before the old active peer receives BTA_AV_SUSPEND_EVT.
                                    // Wait for active's REMOTE_SUSPEND/STOPPED before promoting this already-started peer.
                                    shouldSwitch = !activeStreaming;
                                }
                            }
                            if (shouldSwitch) {
                                XposedBridge.log(TAG + "STARTED promotion: "
                                        + addrOf(active) + " -> " + addr);
                                switchToDevice(sinkSvc, avrcpSvc, device);
                            } else if (active != null && !sameDevice(active, device)) {
                                // Active peer is still AVDTP Started (either playing or waiting on suspend timeout);
                                // keep it in sStreamingDevices so active's suspend promotes it immediately.
                                boolean activePlayingNow;
                                synchronized (sStateLock) {
                                    activePlayingNow = sAvrcpPlayingAddrs.contains(addrOf(active));
                                }
                                XposedBridge.log(TAG + "deferring STARTED from " + addr
                                        + " until " + addrOf(active) + " suspends (activePlaying="
                                        + activePlayingNow + ")");
                                updateStateMachineAudioState(sinkSvc, device, state);
                                param.setResult(null);
                            }
                        } else if (state == AUDIO_STATE_REMOTE_SUSPEND || state == AUDIO_STATE_STOPPED) {
                            Object active;
                            Object nextCandidate = null;
                            synchronized (sStateLock) {
                                sStreamingDevices.remove(addr);
                                active = getActiveDevice(sinkSvc);
                                if (active != null && sameDevice(active, device)) {
                                    nextCandidate = pickBestCandidateLocked(sinkSvc, addr, true);
                                }
                            }
                            if (active != null && !sameDevice(active, device)) {
                                // Background phone paused/stopped: do NOT drop focus/stream for the active phone.
                                XposedBridge.log(TAG + "suppressing background state=" + state + " from "
                                        + addr + " (active=" + addrOf(active) + ")");
                                updateStateMachineAudioState(sinkSvc, device, state);
                                param.setResult(null);
                            } else if (nextCandidate != null) {
                                // Active phone suspended while another phone is already streaming: hand off seamlessly.
                                XposedBridge.log(TAG + "active " + addr + " state=" + state
                                        + " -> promoting streaming peer " + addrOf(nextCandidate));
                                updateStateMachineAudioState(sinkSvc, device, state);
                                switchToDevice(sinkSvc, avrcpSvc, nextCandidate);
                                param.setResult(null);
                            }
                            // Else: active phone suspended with no other streaming peer -> let stock code run
                            // so Android releases audio focus / stops streaming cleanly.
                        }
                    }
                });
    }

    private static void hookSinkConnectionState(Class<?> sinkCls, Class<?> btDevCls) {
        XposedHelpers.findAndHookMethod(sinkCls, "onConnectionStateChangedFromNative",
                btDevCls, int.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        sSinkService = param.thisObject;
                        Object device = param.args[0];
                        int state = ((Integer) param.args[1]).intValue();
                        if (device == null) {
                            return;
                        }
                        if (state == CONN_STATE_DISCONNECTED) {
                            String addr = addrOf(device);
                            synchronized (sStateLock) {
                                sStreamingDevices.remove(addr);
                                sAvrcpPlayingAddrs.remove(addr);
                            }
                        }
                    }
                });
    }

    private static void hookSinkCleanup(Class<?> sinkCls) {
        XposedHelpers.findAndHookMethod(sinkCls, "cleanup", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                synchronized (sStateLock) {
                    sStreamingDevices.clear();
                    sAvrcpPlayingAddrs.clear();
                }
                sSinkService = null;
            }
        });
    }

    private static void hookAvrcpSetActiveDevice(Class<?> avrcpCls, Class<?> btDevCls) {
        XposedHelpers.findAndHookMethod(avrcpCls, "setActiveDevice", btDevCls, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object avrcpSvc = param.thisObject;
                sAvrcpService = avrcpSvc;
                if (Boolean.TRUE.equals(sAllowSetActive.get())) {
                    return;
                }
                Object sinkSvc = resolveSinkService(avrcpSvc);
                if (sinkSvc == null || !isSinkActive(sinkSvc)) {
                    return;
                }
                Object target = param.args[0];
                Object current = getActiveDevice(sinkSvc);

                if (Boolean.TRUE.equals(sInAvrcpConnect.get()) && target != null
                        && current != null && !sameDevice(current, target)
                        && isSinkDeviceConnected(sinkSvc, current)) {
                    XposedBridge.log(TAG + "blocked connect-hijack " + addrOf(current)
                            + " -> " + addrOf(target));
                    param.setResult(Boolean.TRUE);
                    return;
                }

                if (Boolean.TRUE.equals(sInAvrcpRemoveSm.get()) && target == null) {
                    String excluding = addrOf(sRemovingDevice.get());
                    Object fallback;
                    synchronized (sStateLock) {
                        fallback = pickBestCandidateLocked(sinkSvc, excluding, false);
                    }
                    if (fallback != null) {
                        XposedBridge.log(TAG + "disconnect fallback instead of null: "
                                + excluding + " -> " + addrOf(fallback));
                        param.args[0] = fallback;
                    }
                }
            }
        });
    }

    private static void hookAvrcpConnectionState(Class<?> avrcpCls, Class<?> btDevCls) {
        XposedHelpers.findAndHookMethod(avrcpCls, "onConnectionStateChanged",
                boolean.class, boolean.class, btDevCls, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        sAvrcpService = param.thisObject;
                        sInAvrcpConnect.set(Boolean.TRUE);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sInAvrcpConnect.remove();
                    }
                });
    }

    private static void hookAvrcpRemoveStateMachine(Class<?> avrcpCls, Class<?> avrcpSmCls) {
        XposedHelpers.findAndHookMethod(avrcpCls, "removeStateMachine", avrcpSmCls, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                sAvrcpService = param.thisObject;
                Object sm = param.args[0];
                Object dev = null;
                if (sm != null) {
                    try {
                        dev = XposedHelpers.callMethod(sm, "getDevice");
                    } catch (Throwable ignored) {
                    }
                }
                if (dev != null) {
                    String addr = addrOf(dev);
                    synchronized (sStateLock) {
                        sStreamingDevices.remove(addr);
                        sAvrcpPlayingAddrs.remove(addr);
                    }
                }
                sRemovingDevice.set(dev);
                sInAvrcpRemoveSm.set(Boolean.TRUE);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                sInAvrcpRemoveSm.remove();
                sRemovingDevice.remove();
            }
        });
    }

    private static void hookAvrcpPlaybackStatus(Class<?> avrcpCls, Class<?> btDevCls) {
        XposedHelpers.findAndHookMethod(avrcpCls, "onPlaybackStatusChanged",
                btDevCls, int.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Object avrcpSvc = param.thisObject;
                        sAvrcpService = avrcpSvc;
                        Object sinkSvc = resolveSinkService(avrcpSvc);
                        if (sinkSvc == null || !isSinkActive(sinkSvc)) {
                            return;
                        }
                        Object device = param.args[0];
                        int status = ((Integer) param.args[1]).intValue();
                        if (device == null) {
                            return;
                        }
                        String addr = addrOf(device);
                        if (addr.isEmpty()) {
                            return;
                        }

                        Object promote = null;
                        String reason = null;
                        synchronized (sStateLock) {
                            Object active = getActiveDevice(sinkSvc);
                            if (status == PLAYBACK_STATE_PLAYING) {
                                sAvrcpPlayingAddrs.add(addr);
                                if (active == null) {
                                    if (sStreamingDevices.containsKey(addr)) {
                                        promote = device;
                                        reason = "avrcp PLAYING (no active)";
                                    }
                                } else if (!sameDevice(active, device)) {
                                    String activeAddr = addrOf(active);
                                    // Only promote once the old active peer has actually left AVDTP Started.
                                    if (!sStreamingDevices.containsKey(activeAddr)
                                            && sStreamingDevices.containsKey(addr)) {
                                        promote = device;
                                        reason = "avrcp PLAYING while " + activeAddr + " suspended";
                                    }
                                }
                            } else if (status == PLAYBACK_STATE_PAUSED
                                    || status == PLAYBACK_STATE_STOPPED
                                    || status == PLAYBACK_STATE_NONE) {
                                sAvrcpPlayingAddrs.remove(addr);
                            }
                        }
                        if (promote != null) {
                            XposedBridge.log(TAG + reason);
                            switchToDevice(sinkSvc, avrcpSvc, promote);
                        }
                    }
                });
    }

    private static void hookAvrcpPassThrough(Class<?> avrcpNiCls) {
        // Stock AvrcpControllerStateMachine sends PAUSE (70) to any inactive peer reporting PLAYING.
        // Suppress automatic PAUSE for all non-active peers in Input/Dual mode for 100% consistent
        // behavior across all phones/apps (1-tap queue/handoff); manual PAUSE on the active peer
        // and Output mode remain completely untouched.
        XposedHelpers.findAndHookMethod(avrcpNiCls, "sendPassThroughCommand",
                byte[].class, int.class, int.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        int keyCode = ((Integer) param.args[1]).intValue();
                        if (keyCode != 70) {
                            return;
                        }
                        Object sinkSvc = sSinkService;
                        if (sinkSvc == null || !isSinkActive(sinkSvc)) {
                            return;
                        }
                        Object raw = param.args[0];
                        if (!(raw instanceof byte[])) {
                            return;
                        }
                        String targetAddr = bytesToMac((byte[]) raw);
                        if (targetAddr.isEmpty()) {
                            return;
                        }
                        boolean suppress;
                        String activeAddr;
                        synchronized (sStateLock) {
                            Object active = getActiveDevice(sinkSvc);
                            activeAddr = addrOf(active);
                            suppress = !activeAddr.isEmpty() && !activeAddr.equals(targetAddr);
                        }
                        if (suppress) {
                            int keyState = ((Integer) param.args[2]).intValue();
                            if (keyState == 0) {
                                XposedBridge.log(TAG + "suppressing PAUSE(70) to non-active peer "
                                        + targetAddr + " (active=" + activeAddr + ")");
                            }
                            param.setResult(Boolean.TRUE);
                        }
                    }
                });
    }

    private static String bytesToMac(byte[] b) {
        if (b == null || b.length != 6) {
            return "";
        }
        return String.format(java.util.Locale.US, "%02X:%02X:%02X:%02X:%02X:%02X",
                b[0] & 0xff, b[1] & 0xff, b[2] & 0xff, b[3] & 0xff, b[4] & 0xff, b[5] & 0xff);
    }

    private static void switchToDevice(Object sinkSvc, Object avrcpSvc, final Object device) {
        if (sinkSvc == null || device == null) {
            return;
        }
        boolean ok = false;
        sAllowSetActive.set(Boolean.TRUE);
        try {
            if (avrcpSvc != null) {
                Object res = XposedHelpers.callMethod(avrcpSvc, "setActiveDevice", device);
                ok = Boolean.TRUE.equals(res);
            }
            if (!ok) {
                Object res = XposedHelpers.callMethod(sinkSvc, "setActiveDevice", device);
                ok = Boolean.TRUE.equals(res);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "switchToDevice(" + addrOf(device) + ") error: " + t);
        } finally {
            sAllowSetActive.remove();
        }
        if (!ok) {
            XposedBridge.log(TAG + "switchToDevice(" + addrOf(device) + ") returned false");
            return;
        }
        // Native btif_a2dp_sink_restart_session creates a new control block / AudioTrack;
        // if Java already holds mAudioFocus=1, A2dpSinkStreamHandler.requestAudioFocusIfNone()
        // is a no-op, so re-confirm focus+gain immediately and once more after session restart.
        reconfirmFocusIfGranted(sinkSvc, device);
        try {
            Object h = XposedHelpers.getObjectField(sinkSvc, "mHandler");
            if (h instanceof Handler) {
                ((Handler) h).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (sameDevice(getActiveDevice(sinkSvc), device)) {
                            reconfirmFocusIfGranted(sinkSvc, device);
                        }
                    }
                }, 140L);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void reconfirmFocusIfGranted(Object sinkSvc, Object targetDevice) {
        try {
            if (!isSinkActive(sinkSvc) || !sameDevice(getActiveDevice(sinkSvc), targetDevice)) {
                return;
            }
            Object shLock = XposedHelpers.getObjectField(sinkSvc, "mStreamHandlerLock");
            Object sh;
            synchronized (shLock) {
                sh = XposedHelpers.getObjectField(sinkSvc, "mA2dpSinkStreamHandler");
            }
            if (sh == null) {
                return;
            }
            int focus = XposedHelpers.getIntField(sh, "mAudioFocus");
            if (focus == STATE_FOCUS_GRANTED) {
                Object ni = XposedHelpers.getObjectField(sinkSvc, "mNativeInterface");
                if (ni != null) {
                    XposedHelpers.callMethod(ni, "informAudioFocusState", STATE_FOCUS_GRANTED);
                    XposedHelpers.callMethod(ni, "informAudioTrackGain", 1.0f);
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "reconfirmFocusIfGranted error: " + t);
        }
    }

    private static void updateStateMachineAudioState(Object sinkSvc, Object device, int state) {
        try {
            Object sm = XposedHelpers.callMethod(sinkSvc, "getStateMachineForDevice", device);
            if (sm != null) {
                XposedHelpers.callMethod(sm, "onAudioStateChanged", state);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "updateStateMachineAudioState error: " + t);
        }
    }

    private static Object pickBestCandidateLocked(Object sinkSvc, String excludeAddr, boolean streamingOnly) {
        // 1. Prefer most recently started device that is BOTH streaming and AVRCP PLAYING.
        Object newestStreamingPlaying = null;
        Object newestStreaming = null;
        for (Map.Entry<String, Object> e : sStreamingDevices.entrySet()) {
            String a = e.getKey();
            Object d = e.getValue();
            if (a == null || a.equals(excludeAddr) || !isSinkDeviceConnected(sinkSvc, d)) {
                continue;
            }
            newestStreaming = d;
            if (sAvrcpPlayingAddrs.contains(a)) {
                newestStreamingPlaying = d;
            }
        }
        if (newestStreamingPlaying != null) {
            return newestStreamingPlaying;
        }
        if (newestStreaming != null) {
            return newestStreaming;
        }
        if (streamingOnly) {
            return null;
        }
        // 2. Fallback for disconnect: any remaining connected A2DP Sink device (preferring AVRCP PLAYING).
        List<?> connected = getConnectedSinkDevices(sinkSvc);
        Object firstConnected = null;
        for (Object d : connected) {
            if (d == null) {
                continue;
            }
            String a = addrOf(d);
            if (a.isEmpty() || a.equals(excludeAddr)) {
                continue;
            }
            if (sAvrcpPlayingAddrs.contains(a)) {
                return d;
            }
            if (firstConnected == null) {
                firstConnected = d;
            }
        }
        return firstConnected;
    }

    private static boolean isSinkActive(Object sinkSvc) {
        if (sinkSvc == null) {
            return false;
        }
        try {
            Object en = XposedHelpers.callMethod(sinkSvc, "isEnabled");
            return Boolean.TRUE.equals(en);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object getActiveDevice(Object sinkSvc) {
        try {
            return XposedHelpers.callMethod(sinkSvc, "getActiveDevice");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static List<?> getConnectedSinkDevices(Object sinkSvc) {
        try {
            Object list = XposedHelpers.callMethod(sinkSvc, "getConnectedDevices");
            if (list instanceof List<?>) {
                return (List<?>) list;
            }
        } catch (Throwable ignored) {
        }
        return Collections.emptyList();
    }

    private static boolean isSinkDeviceConnected(Object sinkSvc, Object device) {
        if (sinkSvc == null || device == null) {
            return false;
        }
        String target = addrOf(device);
        if (target.isEmpty()) {
            return false;
        }
        for (Object d : getConnectedSinkDevices(sinkSvc)) {
            if (target.equals(addrOf(d))) {
                return true;
            }
        }
        return false;
    }

    private static Object resolveAvrcpService(Object sinkSvc) {
        Object cached = sAvrcpService;
        if (cached != null) {
            return cached;
        }
        try {
            Object adapterSvc = XposedHelpers.callMethod(sinkSvc, "getAdapterService");
            if (adapterSvc != null) {
                Object opt = XposedHelpers.callMethod(adapterSvc, "getAvrcpControllerService");
                if (opt instanceof Optional<?> && ((Optional<?>) opt).isPresent()) {
                    Object svc = ((Optional<?>) opt).get();
                    sAvrcpService = svc;
                    return svc;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object resolveSinkService(Object avrcpSvc) {
        Object cached = sSinkService;
        if (cached != null) {
            return cached;
        }
        try {
            Object adapterSvc = XposedHelpers.callMethod(avrcpSvc, "getAdapterService");
            if (adapterSvc != null) {
                Object opt = XposedHelpers.callMethod(adapterSvc, "getA2dpSinkService");
                if (opt instanceof Optional<?> && ((Optional<?>) opt).isPresent()) {
                    Object svc = ((Optional<?>) opt).get();
                    sSinkService = svc;
                    return svc;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean sameDevice(Object a, Object b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        String aa = addrOf(a);
        String bb = addrOf(b);
        return !aa.isEmpty() && aa.equals(bb);
    }

    private static String addrOf(Object btDevice) {
        if (btDevice == null) {
            return "";
        }
        try {
            Object a = XposedHelpers.callMethod(btDevice, "getAddress");
            return a == null ? "" : String.valueOf(a).trim().toUpperCase(java.util.Locale.US);
        } catch (Throwable ignored) {
            return "";
        }
    }
}
