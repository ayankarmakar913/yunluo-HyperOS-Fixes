package io.github.yunluo.btbigtile;

import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Replaces the Mobile Data ("cell") big tile with Bluetooth ("bt") in HyperOS 4 Control Center
 * and removes Bluetooth from normal small tiles and the Add/Edit tiles menu.
 */
public final class HookInit implements IXposedHookLoadPackage {

    private static final String TAG = "[YunluoBtBigTile] ";
    private static final String SYSUI_PKG = "com.android.systemui";
    private static final String SPEC_BT = "bt";
    private static final String SPEC_CELL = "cell";
    private static final String SPEC_WIFI = "wifi";
    private static final String SPEC_FLASHLIGHT = "flashlight";
    private static final String SPEC_AIRPLANE = "airplane";

    private static final String CLS_PLUGIN_FACTORY = "com.android.systemui.shared.plugins.PluginInstance$PluginFactory";
    private static final String CLS_PLUGIN_INSTANCE_FACTORY = "com.android.systemui.shared.plugins.PluginInstance$Factory";

    private static final String CLS_QS_CONTROLLER = "miui.systemui.controlcenter.qs.QSController";
    private static final String CLS_QS_LIST_CONTROLLER = "miui.systemui.controlcenter.panel.main.qs.QSListController";
    private static final String CLS_TILE_QUERY_HELPER = "miui.systemui.controlcenter.qs.customize.TileQueryHelper";

    private static volatile boolean sSysuiHooked;
    private static volatile XC_MethodHook.Unhook sAttachUnhook;
    private static volatile XC_MethodHook.Unhook sCallOnCreateUnhook;
    private static final AtomicBoolean sBootstrapped = new AtomicBoolean(false);

    private static final Map<ClassLoader, Boolean> sCheckedLoaders =
            Collections.synchronizedMap(new WeakHashMap<ClassLoader, Boolean>());

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!SYSUI_PKG.equals(lpparam.packageName)) {
            return;
        }
        if (lpparam.processName != null && !SYSUI_PKG.equals(lpparam.processName)) {
            return;
        }
        if (sSysuiHooked) {
            return;
        }
        sSysuiHooked = true;

        final ClassLoader sysuiCl = lpparam.classLoader;
        try {
            sAttachUnhook = XposedHelpers.findAndHookMethod(
                    Application.class, "attach", Context.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Context appCtx = (param.thisObject instanceof Context)
                                    ? (Context) param.thisObject
                                    : (param.args != null && param.args.length > 0 && param.args[0] instanceof Context
                                            ? (Context) param.args[0] : null);
                            if (appCtx == null || !SYSUI_PKG.equals(appCtx.getPackageName())) {
                                return;
                            }
                            unhookBootstrap();
                            if (sBootstrapped.compareAndSet(false, true)) {
                                ClassLoader targetCl = (appCtx.getClassLoader() != null)
                                        ? appCtx.getClassLoader() : sysuiCl;
                                installPluginLoaderHooks(targetCl);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "attach hook failed: " + t);
        }

        try {
            sCallOnCreateUnhook = XposedHelpers.findAndHookMethod(
                    Instrumentation.class, "callApplicationOnCreate", Application.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Application app = (param.args != null && param.args.length > 0
                                    && param.args[0] instanceof Application)
                                    ? (Application) param.args[0] : null;
                            if (app == null || !SYSUI_PKG.equals(app.getPackageName())) {
                                return;
                            }
                            unhookBootstrap();
                            if (sBootstrapped.compareAndSet(false, true)) {
                                ClassLoader targetCl = (app.getClassLoader() != null)
                                        ? app.getClassLoader() : sysuiCl;
                                installPluginLoaderHooks(targetCl);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "callApplicationOnCreate hook failed: " + t);
        }
    }

    private static void unhookBootstrap() {
        XC_MethodHook.Unhook a = sAttachUnhook;
        if (a != null) {
            sAttachUnhook = null;
            try {
                a.unhook();
            } catch (Throwable ignored) {
            }
        }
        XC_MethodHook.Unhook b = sCallOnCreateUnhook;
        if (b != null) {
            sCallOnCreateUnhook = null;
            try {
                b.unhook();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void installPluginLoaderHooks(ClassLoader cl) {
        if (cl == null) {
            return;
        }
        int hooks = 0;

        Class<?> pluginFactoryCls = XposedHelpers.findClassIfExists(CLS_PLUGIN_FACTORY, cl);
        if (pluginFactoryCls != null) {
            hooks += hookAllMethodsSafe(pluginFactoryCls, "createPlugin", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object res = param.getResult();
                    if (res != null) {
                        maybeHookPlugin(res.getClass().getClassLoader());
                    }
                }
            });
            hooks += hookAllMethodsSafe(pluginFactoryCls, "createPluginContext", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object res = param.getResult();
                    if (res instanceof Context) {
                        maybeHookPlugin(((Context) res).getClassLoader());
                    }
                }
            });
        }

        Class<?> instanceFactoryCls = XposedHelpers.findClassIfExists(CLS_PLUGIN_INSTANCE_FACTORY, cl);
        if (instanceFactoryCls != null) {
            hooks += hookAllMethodsSafe(instanceFactoryCls, "create", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object instance = param.getResult();
                    if (instance == null) {
                        return;
                    }
                    try {
                        Object pCtx = XposedHelpers.callMethod(instance, "getPluginContext");
                        if (pCtx instanceof Context) {
                            maybeHookPlugin(((Context) pCtx).getClassLoader());
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }

        XposedBridge.log(TAG + "Initialized SystemUI bootstrap, plugin loader hooks=" + hooks);
    }

    private static void maybeHookPlugin(ClassLoader cl) {
        if (cl == null) {
            return;
        }
        synchronized (sCheckedLoaders) {
            if (sCheckedLoaders.containsKey(cl)) {
                return;
            }
            sCheckedLoaders.put(cl, Boolean.TRUE);
        }

        Class<?> qsControllerCls = XposedHelpers.findClassIfExists(CLS_QS_CONTROLLER, cl);
        if (qsControllerCls == null) {
            return;
        }

        int count = 0;

        // 1. Force Wi-Fi big-tile style (["wifi", "bt"]) instead of mobile style (["wifi", "cell"]).
        count += hookMethodSafe(qsControllerCls, "supportMobileTilesStyle", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(Boolean.FALSE);
            }
        });

        // 2. Ensure card-style big tile specs replace "cell" with "bt".
        XC_MethodHook swapCellToBtListHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (res instanceof List<?>) {
                    param.setResult(replaceCellWithBt((List<?>) res));
                }
            }
        };
        count += hookMethodSafe(qsControllerCls, "getCardStyleTileSpecs", swapCellToBtListHook);
        count += hookMethodSafe(qsControllerCls, "getCompactCardStyleTileSpecs", swapCellToBtListHook);

        // 3. Ensure "bt", "flashlight", and "airplane" are excluded from small tiles and Add/Edit menu.
        XC_MethodHook ensureExcludedHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (res instanceof List<?>) {
                    @SuppressWarnings("unchecked")
                    List<Object> list = (List<Object>) res;
                    String[] required = { SPEC_WIFI, SPEC_BT, SPEC_FLASHLIGHT, SPEC_AIRPLANE };
                    for (String spec : required) {
                        if (!containsSpec(list, spec)) {
                            try {
                                list.add(spec);
                            } catch (UnsupportedOperationException ignored) {
                                ArrayList<Object> copy = new ArrayList<Object>(list);
                                copy.add(spec);
                                list = copy;
                                param.setResult(copy);
                            }
                        }
                    }
                }
            }
        };
        count += hookMethodSafe(qsControllerCls, "getCreateStartExcludeTileSpecs", ensureExcludedHook);
        count += hookMethodSafe(qsControllerCls, "getQsListExcludeTileSpecs", ensureExcludedHook);

        // 4. Block "bt", "flashlight", and "airplane" from TileQueryHelper stock tile creation for the Add/Edit menu.
        Class<?> tileQueryHelperCls = XposedHelpers.findClassIfExists(CLS_TILE_QUERY_HELPER, cl);
        if (tileQueryHelperCls != null) {
            count += hookAllMethodsSafe(tileQueryHelperCls, "createStockTileInfo", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 1 || param.args[0] == null) {
                        return;
                    }
                    try {
                        Object spec = XposedHelpers.callMethod(param.args[0], "getTileSpec");
                        if (spec instanceof String && isHiddenSmallTile((String) spec)) {
                            param.setResult(null);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }

        // 5. Filter "bt", "flashlight", and "airplane" out of QSListController small tiles and Add/Edit tile lists.
        Class<?> qsListControllerCls = XposedHelpers.findClassIfExists(CLS_QS_LIST_CONTROLLER, cl);
        if (qsListControllerCls != null) {
            count += hookAllMethodsSafe(qsListControllerCls, "distributeTileInfo", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof List<?>)) {
                        return;
                    }
                    List<?> raw = (List<?>) param.args[0];
                    ArrayList<Object> filtered = new ArrayList<Object>(raw.size());
                    for (Object item : raw) {
                        if (item != null && isHiddenSmallTile(safeGetSpec(item))) {
                            continue;
                        }
                        filtered.add(item);
                    }
                    param.args[0] = filtered;
                }
            });

            count += hookAllMethodsSafe(qsListControllerCls, "distributeTiles", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object added = XposedHelpers.getObjectField(param.thisObject, "addedTiles");
                        if (added instanceof List<?>) {
                            Iterator<?> it = ((List<?>) added).iterator();
                            while (it.hasNext()) {
                                Object rec = it.next();
                                if (rec != null && isHiddenSmallTile(safeGetSpec(rec))) {
                                    try {
                                        XposedHelpers.callMethod(rec, "removeCallback");
                                    } catch (Throwable ignored) {
                                    }
                                    it.remove();
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }

        XposedBridge.log(TAG + "Hooked MIUISystemUIPlugin (" + count + " hooks installed)");
    }

    private static List<String> replaceCellWithBt(List<?> input) {
        ArrayList<String> out = new ArrayList<String>(2);
        boolean hasBt = false;
        for (Object item : input) {
            if (!(item instanceof String)) {
                continue;
            }
            String spec = (String) item;
            if (SPEC_CELL.equals(spec)) {
                if (!hasBt) {
                    out.add(SPEC_BT);
                    hasBt = true;
                }
            } else {
                if (SPEC_BT.equals(spec)) {
                    hasBt = true;
                }
                out.add(spec);
            }
        }
        if (!hasBt) {
            if (!out.contains(SPEC_WIFI)) {
                out.add(0, SPEC_WIFI);
            }
            out.add(SPEC_BT);
        }
        return out;
    }

    private static boolean isHiddenSmallTile(String spec) {
        return SPEC_BT.equals(spec)
                || SPEC_FLASHLIGHT.equals(spec)
                || SPEC_AIRPLANE.equals(spec);
    }

    private static boolean containsSpec(List<?> list, String target) {
        for (Object item : list) {
            if (target.equals(item)) {
                return true;
            }
        }
        return false;
    }

    private static String safeGetSpec(Object obj) {
        try {
            Object spec = XposedHelpers.callMethod(obj, "getSpec");
            return spec instanceof String ? (String) spec : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int hookMethodSafe(Class<?> cls, String methodName, Object... parameterTypesAndCallback) {
        try {
            XposedHelpers.findAndHookMethod(cls, methodName, parameterTypesAndCallback);
            return 1;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hook " + cls.getName() + "." + methodName + ": " + t);
            return 0;
        }
    }

    private static int hookAllMethodsSafe(Class<?> cls, String methodName, XC_MethodHook callback) {
        if (cls == null) {
            return 0;
        }
        try {
            return XposedBridge.hookAllMethods(cls, methodName, callback).size();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hookAll " + cls.getName() + "." + methodName + ": " + t);
            return 0;
        }
    }
}
