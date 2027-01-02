package io.github.yunluo.a2dpdualxorgate;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * In-process Java-only source-XOR-sink connection gate for Dual (concurrent) mode.
 *
 * Active ONLY when both A2dpService and A2dpSinkService are enabled (Dual mode).
 * Clean no-op in Output and Input modes. Never mutates stored connection policies,
 * so A2dpHelperMain guard_locks stay uncorrupted as a fallback safety net.
 * Every hook body is fail-open (try/catch).
 */
public final class DualXorGateHook implements IXposedHookLoadPackage {
    private static final String TAG = "[DualXorGate] ";
    private static final String TARGET_PKG = "com.android.bluetooth";

    private static final String CLS_A2DP_SVC = "com.android.bluetooth.a2dp.A2dpService";
    private static final String CLS_HEADSET_SVC = "com.android.bluetooth.hfp.HeadsetService";
    private static final String CLS_SINK_SVC = "com.android.bluetooth.a2dpsink.A2dpSinkService";
    private static final String CLS_SINK_SM_DISCONN =
            "com.android.bluetooth.a2dpsink.A2dpSinkStateMachine$Disconnected";
    private static final String CLS_BT_DEVICE = "android.bluetooth.BluetoothDevice";

    private static final int STATE_CONNECTING = 1;
    private static final int STATE_CONNECTED = 2;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        ClassLoader cl = lpparam.classLoader;
        Class<?> btDevCls = XposedHelpers.findClassIfExists(CLS_BT_DEVICE, cl);
        Class<?> a2dpCls = XposedHelpers.findClassIfExists(CLS_A2DP_SVC, cl);
        Class<?> headsetCls = XposedHelpers.findClassIfExists(CLS_HEADSET_SVC, cl);
        Class<?> sinkCls = XposedHelpers.findClassIfExists(CLS_SINK_SVC, cl);
        Class<?> sinkDisconnCls = XposedHelpers.findClassIfExists(CLS_SINK_SM_DISCONN, cl);
        if (btDevCls == null || a2dpCls == null || sinkCls == null) {
            XposedBridge.log(TAG + "required profile classes missing; skipping.");
            return;
        }

        // Outgoing gates (0 ms reject) + incoming gates (reject before STATE_CONNECTED / chime).
        hookSinkSideOutgoing(a2dpCls, btDevCls, "A2dpService");
        hookSinkSideIncoming(a2dpCls, btDevCls, "okToConnect", "A2dpService");
        if (headsetCls != null) {
            hookSinkSideOutgoing(headsetCls, btDevCls, "HeadsetService");
            hookSinkSideIncoming(headsetCls, btDevCls, "okToAcceptConnection", "HeadsetService");
        }
        hookSourceSideOutgoing(sinkCls, btDevCls);
        if (sinkDisconnCls != null) {
            hookSourceSideIncoming(sinkDisconnCls);
        }

        XposedBridge.log(TAG + "hooks installed in " + TARGET_PKG);
    }

    private static void hookSinkSideOutgoing(Class<?> cls, Class<?> btDevCls, final String label) {
        try {
            XposedHelpers.findAndHookMethod(cls, "connect", btDevCls, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object svc = param.thisObject;
                        if (shouldRejectSinkSide(svc)) {
                            XposedBridge.log(TAG + "reject outgoing " + label + " -> "
                                    + addrOf(param.args[0]) + " (source owns Dual)");
                            param.setResult(Boolean.FALSE);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + label + ".connect error (fail-open): " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "failed hooking " + label + ".connect: " + t);
        }
    }

    private static void hookSinkSideIncoming(Class<?> cls, Class<?> btDevCls,
            final String methodName, final String label) {
        try {
            XposedHelpers.findAndHookMethod(cls, methodName, btDevCls, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object svc = param.thisObject;
                                if (shouldRejectSinkSide(svc)) {
                                    XposedBridge.log(TAG + "reject " + label + "." + methodName
                                            + " -> " + addrOf(param.args[0])
                                            + " isOutgoing=" + param.args[1]
                                            + " (source owns Dual)");
                                    param.setResult(Boolean.FALSE);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + label + "." + methodName
                                        + " error (fail-open): " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "failed hooking " + label + "." + methodName + ": " + t);
        }
    }

    private static void hookSourceSideOutgoing(Class<?> sinkCls, Class<?> btDevCls) {
        try {
            XposedHelpers.findAndHookMethod(sinkCls, "connect", btDevCls, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object sinkSvc = param.thisObject;
                        if (shouldRejectSourceSide(sinkSvc)) {
                            XposedBridge.log(TAG + "reject outgoing A2dpSinkService -> "
                                    + addrOf(param.args[0]) + " (sink owns Dual)");
                            param.setResult(Boolean.FALSE);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "A2dpSinkService.connect error (fail-open): " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "failed hooking A2dpSinkService.connect: " + t);
        }
    }

    private static void hookSourceSideIncoming(Class<?> sinkDisconnCls) {
        try {
            XposedHelpers.findAndHookMethod(sinkDisconnCls, "processConnectionEvent", int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                int state = ((Integer) param.args[0]).intValue();
                                if (state != STATE_CONNECTING && state != STATE_CONNECTED) {
                                    return;
                                }
                                Object sm = XposedHelpers.getObjectField(param.thisObject, "this$0");
                                if (sm == null) {
                                    return;
                                }
                                Object sinkSvc = XposedHelpers.getObjectField(sm, "mService");
                                if (!shouldRejectSourceSide(sinkSvc)) {
                                    return;
                                }
                                Object dev = XposedHelpers.getObjectField(sm, "mDevice");
                                Object ni = XposedHelpers.getObjectField(sm, "mNativeInterface");
                                XposedBridge.log(TAG + "reject incoming A2dpSink from "
                                        + addrOf(dev) + " state=" + state + " (sink owns Dual)");
                                if (ni != null && dev != null) {
                                    XposedHelpers.callMethod(ni, "disconnectA2dpSink", dev);
                                }
                                param.setResult(null);
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "A2dpSinkSM.processConnectionEvent error"
                                        + " (fail-open): " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "failed hooking A2dpSinkSM$Disconnected: " + t);
        }
    }

    /**
     * Source owns Dual iff A2dpSinkService has >= 1 connected device.
     * Multiple source devices (up to 5) are allowed; all sink devices are rejected.
     */
    private static boolean shouldRejectSinkSide(Object profileSvc) {
        Object adapterSvc = getAdapterService(profileSvc);
        if (adapterSvc == null) {
            return false;
        }
        Object a2dpSvc = getOptionalService(adapterSvc, "getA2dpService");
        Object sinkSvc = getOptionalService(adapterSvc, "getA2dpSinkService");
        if (!isEnabled(a2dpSvc) || !isEnabled(sinkSvc)) {
            return false; // Output or Input mode -> clean no-op
        }
        return hasConnectedDevices(sinkSvc);
    }

    /**
     * Sink owns Dual iff no source device is connected AND A2dpService or HeadsetService
     * has >= 1 connected device (source-wins tie-breaker matches A2dpHelperMain).
     */
    private static boolean shouldRejectSourceSide(Object profileSvc) {
        Object adapterSvc = getAdapterService(profileSvc);
        if (adapterSvc == null) {
            return false;
        }
        Object a2dpSvc = getOptionalService(adapterSvc, "getA2dpService");
        Object sinkSvc = getOptionalService(adapterSvc, "getA2dpSinkService");
        if (!isEnabled(a2dpSvc) || !isEnabled(sinkSvc)) {
            return false; // Output or Input mode -> clean no-op
        }
        if (hasConnectedDevices(sinkSvc)) {
            return false; // Source owns Dual -> allow up to 5 sources
        }
        if (hasConnectedDevices(a2dpSvc)) {
            return true;
        }
        Object headsetSvc = getOptionalService(adapterSvc, "getHeadsetService");
        return hasConnectedDevices(headsetSvc);
    }

    private static Object getAdapterService(Object profileSvc) {
        if (profileSvc == null) {
            return null;
        }
        try {
            return XposedHelpers.callMethod(profileSvc, "getAdapterService");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object getOptionalService(Object adapterSvc, String getter) {
        try {
            Object opt = XposedHelpers.callMethod(adapterSvc, getter);
            if (opt instanceof Optional<?> && ((Optional<?>) opt).isPresent()) {
                return ((Optional<?>) opt).get();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isEnabled(Object profileSvc) {
        if (profileSvc == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(XposedHelpers.callMethod(profileSvc, "isEnabled"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean hasConnectedDevices(Object profileSvc) {
        if (profileSvc == null || !isEnabled(profileSvc)) {
            return false;
        }
        try {
            Object res = XposedHelpers.callMethod(profileSvc, "getConnectedDevices");
            List<?> list = (res instanceof List<?>) ? (List<?>) res : Collections.emptyList();
            return !list.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String addrOf(Object btDevice) {
        if (btDevice == null) {
            return "";
        }
        try {
            Object a = XposedHelpers.callMethod(btDevice, "getAddress");
            return a == null ? "" : String.valueOf(a).trim().toUpperCase(Locale.US);
        } catch (Throwable ignored) {
            return "";
        }
    }
}
