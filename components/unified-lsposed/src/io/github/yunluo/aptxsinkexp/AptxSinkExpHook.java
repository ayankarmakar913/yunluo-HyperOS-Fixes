package io.github.yunluo.aptxsinkexp;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;
import java.io.File;
import java.lang.reflect.Method;

public class AptxSinkExpHook implements IXposedHookLoadPackage {
    private static volatile boolean sDone = false;
    private static volatile String sLibPath = null;
    private static native boolean nativeInstall();

    private static String resolveLibPath() {
        if (sLibPath != null) return sLibPath;
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Method cur = atCls.getMethod("currentActivityThread");
            Object at = cur.invoke(null);
            if (at == null) return null;
            Object ctx = atCls.getMethod("getSystemContext").invoke(at);
            if (ctx == null) return null;
            Object pm = ctx.getClass().getMethod("getPackageManager").invoke(ctx);
            Object ai = pm.getClass().getMethod("getApplicationInfo", String.class, int.class)
                .invoke(pm, "io.github.yunluo.hyperosfixes", 0);
            String nativeDir = (String) ai.getClass().getField("nativeLibraryDir").get(ai);
            if (nativeDir != null) {
                sLibPath = nativeDir + "/libaptx_sink.so";
            }
        } catch (Throwable t) {
            XposedBridge.log("[AptxSinkExp] resolveLibPath error: " + t);
        }
        return sLibPath;
    }

    private static synchronized void tryInstall() {
        if (sDone) return;
        try {
            String libPath = resolveLibPath();
            if (libPath == null || !new File(libPath).exists()) {
                XposedBridge.log("[AptxSinkExp] missing lib: " + libPath);
                return;
            }
            System.load(libPath);
            boolean ok = nativeInstall();
            sDone = ok;
            XposedBridge.log("[AptxSinkExp] nativeInstall(" + libPath + ") -> " + ok);
        } catch (Throwable t) {
            XposedBridge.log("[AptxSinkExp] install error: " + t);
        }
    }

    @Override
    public void handleLoadPackage(final LoadPackageParam lpparam) {
        if (!"com.android.bluetooth".equals(lpparam.packageName)) return;
        try {
            XposedBridge.log("[AptxSinkExp] handleLoadPackage com.android.bluetooth, libPath=" + resolveLibPath());

            Class<?> aniCls = XposedHelpers.findClassIfExists(
                "com.android.bluetooth.btservice.AdapterNativeInterface", lpparam.classLoader);
            Class<?> asCls = XposedHelpers.findClassIfExists(
                "com.android.bluetooth.btservice.AdapterService", lpparam.classLoader);
            Class<?> apCls = XposedHelpers.findClassIfExists(
                "com.android.bluetooth.btservice.AdapterProperties", lpparam.classLoader);
            if (aniCls != null && asCls != null && apCls != null) {
                XposedHelpers.findAndHookMethod(
                    aniCls, "init",
                    asCls, apCls, boolean.class, boolean.class, int.class, boolean.class, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            XposedBridge.log("[AptxSinkExp] AdapterNativeInterface.init(before) -> installing native hooks");
                            tryInstall();
                        }
                    });
            } else {
                XposedBridge.log("[AptxSinkExp] AdapterNativeInterface classes not found!");
            }

            Class<?> sinkNiCls = XposedHelpers.findClassIfExists(
                "com.android.bluetooth.a2dpsink.A2dpSinkNativeInterface", lpparam.classLoader);
            if (sinkNiCls != null) {
                XposedHelpers.findAndHookMethod(sinkNiCls, "init", int.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!sDone) {
                            XposedBridge.log("[AptxSinkExp] A2dpSinkNativeInterface.init(before) -> retry native hooks");
                            tryInstall();
                        }
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log("[AptxSinkExp] handleLoadPackage error: " + t);
        }
    }
}
