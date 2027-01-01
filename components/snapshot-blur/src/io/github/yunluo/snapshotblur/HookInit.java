package io.github.yunluo.snapshotblur;

import android.app.Application;
import android.app.Instrumentation;
import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.BlendMode;
import android.graphics.BlendModeColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemProperties;
import android.provider.Settings;
import android.view.View;

import java.io.PrintWriter;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class HookInit implements IXposedHookLoadPackage {
    private static final String TAG = "[YunluoSnapshotBlur] ";
    private static final String SYSUI_PKG = "com.android.systemui";

    // HyperOS Display -> Advanced textures (1 = ON -> no static blur, 0 = OFF -> static snapshot blur)
    private static final String SETTING_ADV_TEXTURES = "background_blur_enable";

    // Migrated exact settings from /data/adb/yunluo_snapshot_blur/config.env
    private static final int BAKED_SCALE = 1;
    private static final int BAKED_RATIO = 60;
    private static final boolean BAKED_CAPTURE_IN_BG = false;
    private static final int BAKED_DIM = 30;
    private static final int BAKED_SAT = 130;
    private static final int BAKED_BRIGHT = 100;
    private static final int BAKED_CONTRAST = 100;
    private static final boolean BAKED_QS_STATIC = true;

    private static final String PROP_MODE = "debug.sysui.screenshot_blur";
    private static final String PROP_SCALE = "debug.sysui.screenshot_blur.scale";
    private static final String PROP_RATIO = "debug.sysui.screenshot_blur.ratio";
    private static final String PROP_BG = "debug.sysui.screenshot_blur.capture_in_bg";

    private static final String CLS_SHADE_BLUR = "com.miui.systemui.shade.blur.ShadeBlurController";
    private static final String CLS_SHADE_BLUR_MI_OPEN_LAMBDA = CLS_SHADE_BLUR + "$miBlurOpen$1";
    private static final String CLS_BLEND_IMPL = "com.miui.systemui.shade.blur.ShadeBlendBlurControllerImpl";
    private static final String CLS_BLUR_PROVIDER = CLS_BLEND_IMPL + "$BlurProvider";
    private static final String CLS_BLEND_BG = CLS_BLEND_IMPL + "$BlendBackground";
    private static final String CLS_SOLID_BG = "com.miui.systemui.shade.blur.ShadeSolidBackgroundController";
    private static final String CLS_SOLID_COLLECTOR = CLS_SOLID_BG + "$start$3$1$1";
    private static final String CLS_SOLID_LAMBDA0 = CLS_SOLID_BG + "$$ExternalSyntheticLambda0";
    private static final String CLS_WINDOW_BLUR_IMPL = "com.miui.systemui.shade.blur.ShadeWindowBlurControllerImpl";
    private static final String CLS_SCREENSHOT_HELPER = "com.miui.systemui.shade.blur.ScreenshotDrawableHelper";
    private static final String CLS_SCREENSHOT_LAMBDA0 = CLS_SCREENSHOT_HELPER + "$$ExternalSyntheticLambda0";
    private static final String CLS_SYSUI_BLUR_UTILS = "com.android.systemui.statusbar.notification.utils.BlurUtilsImpl";
    private static final String CLS_SF_BLUR_UTILS = "com.android.systemui.statusbar.BlurUtils";

    private static final String CLS_PLUGIN_CTX_WRAPPER = "com.android.systemui.shared.plugins.PluginInstance$PluginContextWrapper";
    private static final String CLS_PLUGIN_FACTORY = "com.android.systemui.shared.plugins.PluginInstance$PluginFactory";
    private static final String CLS_PLUGIN_INSTANCE_FACTORY = "com.android.systemui.shared.plugins.PluginInstance$Factory";

    private static volatile boolean sSysuiHooked;
    private static volatile boolean sSnapshotActive = true;
    private static volatile int sLastAdvTextures = -1;
    private static volatile boolean sInShadeStart;
    private static volatile boolean sPluginLoaded;
    private static volatile int sBlendHooks;
    private static volatile int sRenderEffectHooks;
    private static volatile int sPluginHooks;

    private static volatile ClassLoader sSysuiCl;
    private static volatile Context sSysuiCtx;
    private static volatile Object sShadeBlurCtrl;
    private static volatile Object sSolidBgCtrl;
    private static volatile Object sBlendBlurCtrl;
    private static volatile Object sWindowBlurCtrl;
    private static volatile Object sScreenshotHelper;
    private static volatile Object sKotlinUnit;

    private static volatile XC_MethodHook.Unhook sAttachUnhook;
    private static volatile XC_MethodHook.Unhook sCallOnCreateUnhook;

    private static final AtomicBoolean sBootstrapped = new AtomicBoolean(false);
    private static final AtomicBoolean sObserverRegistered = new AtomicBoolean(false);

    private static final ThreadLocal<Boolean> sReadingRawProp = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static final Map<ClassLoader, Boolean> sCheckedLoaders =
            Collections.synchronizedMap(new WeakHashMap<ClassLoader, Boolean>());

    private interface Condition {
        boolean test();
    }

    private static final Condition COND_SNAPSHOT = new Condition() {
        @Override
        public boolean test() {
            return isSnapshotActive();
        }
    };

    private static final Condition COND_QS_STATIC = new Condition() {
        @Override
        public boolean test() {
            return isQsStaticMode();
        }
    };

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
                                bootstrapSystemUi(appCtx, targetCl);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(t);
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
                                bootstrapSystemUi(app, targetCl);
                            } else if (!sObserverRegistered.get()) {
                                registerAdvTexturesObserver(app);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static void unhookBootstrap() {
        XC_MethodHook.Unhook h1 = sAttachUnhook;
        if (h1 != null) {
            sAttachUnhook = null;
            try {
                h1.unhook();
            } catch (Throwable ignored) {
            }
        }
        XC_MethodHook.Unhook h2 = sCallOnCreateUnhook;
        if (h2 != null) {
            sCallOnCreateUnhook = null;
            try {
                h2.unhook();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void bootstrapSystemUi(Context ctx, ClassLoader cl) {
        sSysuiCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        sSysuiCl = cl;
        sKotlinUnit = resolveKotlinUnit(cl);

        boolean advOn = readAdvTexturesEnabled(sSysuiCtx);
        sSnapshotActive = !advOn;

        registerAdvTexturesObserver(sSysuiCtx);

        XposedBridge.log(TAG + "Bootstrapping seamless backend v3.1.0 (advTextures=" + (advOn ? 1 : 0)
                + ", snapshotActive=" + sSnapshotActive
                + ", scale=" + BAKED_SCALE
                + ", ratio=" + BAKED_RATIO
                + ", dim=" + BAKED_DIM
                + ", sat=" + BAKED_SAT + ")");

        hookSystemPropertiesForSysui();
        syncStaticDebugFields(cl, sSnapshotActive);
        hookShadeBlurState(cl);
        hookSolidBgController(cl);
        hookBlendBlurController(cl);
        hookWindowBlurController(cl);
        hookRenderEffectEngine(cl);
        hookModalContainerBlur(cl);
        hookPluginLoaders(cl);
    }

    private static Object resolveKotlinUnit(ClassLoader cl) {
        try {
            Class<?> unitCls = XposedHelpers.findClassIfExists("kotlin.Unit", cl);
            if (unitCls != null) {
                return XposedHelpers.getStaticObjectField(unitCls, "INSTANCE");
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean readAdvTexturesEnabled(Context ctx) {
        if (ctx == null) {
            return sLastAdvTextures == 1;
        }
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (cr != null) {
                int val = Settings.Secure.getInt(cr, SETTING_ADV_TEXTURES, 0);
                sLastAdvTextures = (val == 1) ? 1 : 0;
                return sLastAdvTextures == 1;
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
        return false;
    }

    private static boolean isSnapshotActive() {
        return sInShadeStart || sSnapshotActive;
    }

    private static boolean isQsStaticMode() {
        return sSnapshotActive && BAKED_QS_STATIC;
    }

    private static void registerAdvTexturesObserver(Context ctx) {
        if (ctx == null || sObserverRegistered.get()) {
            return;
        }
        try {
            Context appCtx = ctx.getApplicationContext();
            final Context observeCtx = (appCtx != null) ? appCtx : ctx;
            ContentResolver cr = observeCtx.getContentResolver();
            Uri uri = Settings.Secure.getUriFor(SETTING_ADV_TEXTURES);
            if (cr != null && uri != null && sObserverRegistered.compareAndSet(false, true)) {
                try {
                    cr.registerContentObserver(uri, false, new ContentObserver(new Handler(Looper.getMainLooper())) {
                        @Override
                        public void onChange(boolean selfChange) {
                            boolean advOn = readAdvTexturesEnabled(observeCtx);
                            applyModeSeamless(advOn);
                        }
                    });
                    XposedBridge.log(TAG + "Registered seamless observer for " + SETTING_ADV_TEXTURES);
                } catch (Throwable inner) {
                    sObserverRegistered.set(false);
                    throw inner;
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static void applyModeSeamless(final boolean advTexturesOn) {
        final boolean wantSnapshot = !advTexturesOn;
        if (wantSnapshot == sSnapshotActive) {
            return;
        }
        sSnapshotActive = wantSnapshot;
        XposedBridge.log(TAG + "Seamless switch -> advTextures=" + (advTexturesOn ? 1 : 0)
                + ", snapshotActive=" + wantSnapshot + " (NO SystemUI restart)");

        ClassLoader cl = sSysuiCl;
        if (cl != null) {
            syncStaticDebugFields(cl, wantSnapshot);
        }

        // 1. Update ShadeBlurController.screenshotBlur & miBlurOpen StateFlow
        Object shadeCtrl = sShadeBlurCtrl;
        if (shadeCtrl != null) {
            try {
                XposedHelpers.setBooleanField(shadeCtrl, "screenshotBlur", wantSnapshot);
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
            try {
                Object miBlurOpenFlow = XposedHelpers.getObjectField(shadeCtrl, "miBlurOpen");
                setReadonlyStateFlowValue(miBlurOpenFlow, Boolean.valueOf(advTexturesOn));
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
        }

        // 2. Update ShadeSolidBackgroundController & ScreenshotDrawableHelper
        Object solidCtrl = sSolidBgCtrl;
        Object ssHelper = sScreenshotHelper;
        if (ssHelper == null && solidCtrl != null) {
            try {
                ssHelper = XposedHelpers.getObjectField(solidCtrl, "screenshotDrawableHelper");
                sScreenshotHelper = ssHelper;
            } catch (Throwable ignored) {
            }
        }

        if (wantSnapshot) {
            // Advanced textures OFF -> enforce static snapshot blur in QS / Notification Shade
            disableBlendProvidersNow();
            if (solidCtrl != null) {
                try {
                    XposedHelpers.setBooleanField(solidCtrl, "ctrlRenderEffectApplied", false);
                    XposedHelpers.setBooleanField(solidCtrl, "windowRenderEffectApplied", false);
                    XposedHelpers.callMethod(solidCtrl, "updateWindow");
                    XposedHelpers.callMethod(solidCtrl, "updateCtrl$1");
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        } else {
            // Advanced textures ON -> remove static snapshot blur and let stock live blur run untouched
            if (ssHelper != null) {
                try {
                    Object drawableFlow = XposedHelpers.getObjectField(ssHelper, "drawable");
                    if (drawableFlow != null) {
                        XposedHelpers.callMethod(drawableFlow, "setValue", new Class<?>[]{Object.class}, (Object) null);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (solidCtrl != null) {
                try {
                    clearLazyViewOverlay(solidCtrl, "windowBackground");
                    clearLazyViewOverlay(solidCtrl, "controlCenterBackground");
                    XposedHelpers.setBooleanField(solidCtrl, "ctrlRenderEffectApplied", false);
                    XposedHelpers.setBooleanField(solidCtrl, "windowRenderEffectApplied", false);
                    XposedHelpers.callMethod(solidCtrl, "updateWindow");
                    XposedHelpers.callMethod(solidCtrl, "updateCtrl$1");
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
            restoreBlendProvidersNow();
        }

        // 3. Poke ShadeWindowBlurControllerImpl to sync SurfaceFlinger live blur radius
        Object winCtrl = sWindowBlurCtrl;
        if (winCtrl != null) {
            try {
                Object runnable = XposedHelpers.getObjectField(winCtrl, "updateBlurRatioRunnable");
                if (runnable instanceof Runnable) {
                    new Handler(Looper.getMainLooper()).post((Runnable) runnable);
                }
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
        }
    }

    private static void setReadonlyStateFlowValue(Object readonlyFlow, Object value) {
        if (readonlyFlow == null) {
            return;
        }
        try {
            Object delegate = XposedHelpers.getObjectField(readonlyFlow, "$$delegate_0");
            if (delegate != null) {
                XposedHelpers.callMethod(delegate, "setValue", value);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "setReadonlyStateFlowValue failed: " + t);
        }
    }

    private static void clearLazyViewOverlay(Object solidCtrl, String fieldName) {
        try {
            Object lazy = XposedHelpers.getObjectField(solidCtrl, fieldName);
            if (lazy == null) {
                return;
            }
            Object vObj = XposedHelpers.callMethod(lazy, "get");
            if (vObj instanceof View) {
                View v = (View) vObj;
                v.setRenderEffect(null);
                v.setAlpha(1f);
                v.setBackground(null);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void disableBlendProvidersNow() {
        Object blendCtrl = sBlendBlurCtrl;
        if (blendCtrl == null) {
            return;
        }
        String[] providers = {"combinedBlurProvider", "notificationBlurProvider", "controlCenterBlurProvider"};
        for (String name : providers) {
            try {
                Object p = XposedHelpers.getObjectField(blendCtrl, name);
                if (p != null) {
                    XposedHelpers.callMethod(p, "setEnabled", Boolean.FALSE);
                    XposedHelpers.callMethod(p, "setPassBlur", Boolean.FALSE);
                    XposedHelpers.callMethod(p, "setBlurRatio", Float.valueOf(0f));
                    XposedHelpers.callMethod(p, "updateMaxRadius",
                            Integer.valueOf(0), Integer.valueOf(0), Integer.valueOf(0));
                }
            } catch (Throwable ignored) {
            }
        }
        String[] bgs = {"combinedBlendBackground", "notificationBlendBackground", "controlCenterBlendBackground"};
        for (String name : bgs) {
            try {
                Object bg = XposedHelpers.getObjectField(blendCtrl, name);
                if (bg != null) {
                    XposedHelpers.callMethod(bg, "setEnabled", Boolean.FALSE);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void restoreBlendProvidersNow() {
        Object blendCtrl = sBlendBlurCtrl;
        if (blendCtrl == null) {
            return;
        }
        try {
            XposedHelpers.callMethod(blendCtrl, "updateMaxBlurRadius", Boolean.FALSE);
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.callMethod(blendCtrl, "updateCombined");
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.callMethod(blendCtrl, "updateBlendColors");
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.callMethod(blendCtrl, "updateDimColor");
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.callMethod(blendCtrl, "updatePassBlurFps");
        } catch (Throwable ignored) {
        }
    }

    private static void hookSystemPropertiesForSysui() {
        try {
            XposedHelpers.findAndHookMethod(
                    SystemProperties.class, "getInt", String.class, int.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(sReadingRawProp.get())) {
                                return;
                            }
                            if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) {
                                return;
                            }
                            String key = (String) param.args[0];
                            if (PROP_MODE.equals(key)) {
                                param.setResult(Integer.valueOf(isSnapshotActive() ? -1 : 1));
                            } else if (PROP_SCALE.equals(key)) {
                                param.setResult(Integer.valueOf(BAKED_SCALE));
                            } else if (PROP_RATIO.equals(key)) {
                                param.setResult(Integer.valueOf(BAKED_RATIO));
                            }
                        }
                    });
            XposedHelpers.findAndHookMethod(
                    SystemProperties.class, "getBoolean", String.class, boolean.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(sReadingRawProp.get())) {
                                return;
                            }
                            if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) {
                                return;
                            }
                            String key = (String) param.args[0];
                            if (PROP_BG.equals(key)) {
                                param.setResult(Boolean.valueOf(BAKED_CAPTURE_IN_BG));
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static void syncStaticDebugFields(ClassLoader cl, boolean wantSnapshot) {
        try {
            Class<?> shadeBlurCls = XposedHelpers.findClassIfExists(CLS_SHADE_BLUR, cl);
            if (shadeBlurCls != null) {
                XposedHelpers.setStaticIntField(shadeBlurCls, "DEBUG_USE_SCREENSHOT_BLUR", wantSnapshot ? -1 : 1);
            }
            Class<?> helperCls = XposedHelpers.findClassIfExists(CLS_SCREENSHOT_HELPER, cl);
            if (helperCls != null) {
                XposedHelpers.setStaticIntField(helperCls, "DEBUG_SCALE", BAKED_SCALE);
                XposedHelpers.setStaticIntField(helperCls, "DEBUG_SCREENSHOT_BLUR_RATIO", BAKED_RATIO);
                XposedHelpers.setStaticBooleanField(helperCls, "DEBUG_CAPTURE_IN_BG", BAKED_CAPTURE_IN_BG);
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static void hookShadeBlurState(final ClassLoader cl) {
        hookMethodSafe(cl, CLS_SHADE_BLUR_MI_OPEN_LAMBDA, "invokeSuspend", Object.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (isSnapshotActive()) {
                    param.setResult(Boolean.FALSE);
                }
            }
        });

        final Class<?> shadeBlurCls = XposedHelpers.findClassIfExists(CLS_SHADE_BLUR, cl);
        if (shadeBlurCls == null) {
            return;
        }

        try {
            XposedBridge.hookAllConstructors(shadeBlurCls, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Context ctx = null;
                    if (param.args != null && param.args.length > 1 && param.args[1] instanceof Context) {
                        ctx = (Context) param.args[1];
                    }
                    if (ctx != null) {
                        sSysuiCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
                        sSnapshotActive = !readAdvTexturesEnabled(sSysuiCtx);
                    }
                    syncStaticDebugFields(cl, sSnapshotActive);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    sShadeBlurCtrl = param.thisObject;
                    try {
                        sSolidBgCtrl = XposedHelpers.getObjectField(param.thisObject, "solidBackgroundController");
                        if (sSolidBgCtrl != null) {
                            sScreenshotHelper = XposedHelpers.getObjectField(sSolidBgCtrl, "screenshotDrawableHelper");
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        sBlendBlurCtrl = XposedHelpers.getObjectField(param.thisObject, "blendBlurController");
                    } catch (Throwable ignored) {
                    }
                    try {
                        sWindowBlurCtrl = XposedHelpers.getObjectField(param.thisObject, "windowBlurController");
                    } catch (Throwable ignored) {
                    }

                    Context ctx = null;
                    try {
                        Object c = XposedHelpers.getObjectField(param.thisObject, "context");
                        if (c instanceof Context) {
                            ctx = (Context) c;
                        }
                    } catch (Throwable ignored) {
                    }
                    if (ctx != null) {
                        sSysuiCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
                        sSnapshotActive = !readAdvTexturesEnabled(sSysuiCtx);
                        registerAdvTexturesObserver(sSysuiCtx);
                    }
                    XposedHelpers.setBooleanField(param.thisObject, "screenshotBlur", sSnapshotActive);
                    XposedBridge.log(TAG + "ShadeBlurController ready: advTextures=" + sLastAdvTextures
                            + " snapshotActive=" + sSnapshotActive
                            + " blendHooks=" + sBlendHooks
                            + " renderEffectHooks=" + sRenderEffectHooks);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // Always launch ShadeSolidBackgroundController's screenshot coroutines once so
        // switching Advanced textures ON <-> OFF works seamlessly with zero SystemUI restart.
        try {
            XposedHelpers.findAndHookMethod(shadeBlurCls, "start", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    sShadeBlurCtrl = param.thisObject;
                    sInShadeStart = true;
                    try {
                        XposedHelpers.setBooleanField(param.thisObject, "screenshotBlur", true);
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    sInShadeStart = false;
                    try {
                        XposedHelpers.setBooleanField(param.thisObject, "screenshotBlur", sSnapshotActive);
                    } catch (Throwable ignored) {
                    }
                    try {
                        sSolidBgCtrl = XposedHelpers.getObjectField(param.thisObject, "solidBackgroundController");
                        if (sSolidBgCtrl != null) {
                            sScreenshotHelper = XposedHelpers.getObjectField(sSolidBgCtrl, "screenshotDrawableHelper");
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        sBlendBlurCtrl = XposedHelpers.getObjectField(param.thisObject, "blendBlurController");
                    } catch (Throwable ignored) {
                    }
                    try {
                        sWindowBlurCtrl = XposedHelpers.getObjectField(param.thisObject, "windowBlurController");
                    } catch (Throwable ignored) {
                    }
                    if (sSnapshotActive) {
                        disableBlendProvidersNow();
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(shadeBlurCls, "dump", PrintWriter.class, String[].class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args != null && param.args.length > 0 && param.args[0] instanceof PrintWriter) {
                                PrintWriter pw = (PrintWriter) param.args[0];
                                pw.println("  [YunluoSnapshotBlur] standalone=true version=3.1.0"
                                        + " mode=auto_adv_textures"
                                        + " advTextures=" + sLastAdvTextures
                                        + " snapshotActive=" + sSnapshotActive
                                        + " scale=" + BAKED_SCALE
                                        + " ratio=" + BAKED_RATIO
                                        + " dim=" + BAKED_DIM
                                        + " sat=" + BAKED_SAT
                                        + " blendHooks=" + sBlendHooks
                                        + " renderEffectHooks=" + sRenderEffectHooks
                                        + " pluginLoaded=" + sPluginLoaded
                                        + " pluginHooks=" + sPluginHooks);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static void hookSolidBgController(ClassLoader cl) {
        Class<?> collectorCls = XposedHelpers.findClassIfExists(CLS_SOLID_COLLECTOR, cl);
        if (collectorCls == null) {
            XposedBridge.log(TAG + "Missing class: " + CLS_SOLID_COLLECTOR);
            return;
        }
        hookAllMethodsSafe(collectorCls, "emit", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (sSnapshotActive) {
                    return;
                }
                try {
                    int id = XposedHelpers.getIntField(param.thisObject, "$r8$classId");
                    if (id == 0 && param.args != null && param.args.length > 0 && Boolean.TRUE.equals(param.args[0])) {
                        // Do not capture screenshots while Advanced textures is ON.
                        if (sKotlinUnit != null) {
                            param.setResult(sKotlinUnit);
                        }
                    } else if (id == 1) {
                        // Do not overwrite live-blur shade backgrounds with screenshot/ColorDrawable.
                        if (sKotlinUnit != null) {
                            param.setResult(sKotlinUnit);
                        }
                    }
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        });
    }

    private static void hookWindowBlurController(ClassLoader cl) {
        Class<?> winCls = XposedHelpers.findClassIfExists(CLS_WINDOW_BLUR_IMPL, cl);
        if (winCls != null) {
            hookAllMethodsSafe(winCls, "start", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    sWindowBlurCtrl = param.thisObject;
                }
            });
        }

        // Zero out SurfaceFlinger live blur on the shade window immediately when snapshot mode is active.
        Class<?> blurUtilsCls = XposedHelpers.findClassIfExists(CLS_SF_BLUR_UTILS, cl);
        if (blurUtilsCls != null) {
            hookAllMethodsSafe(blurUtilsCls, "applyBlur", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!sSnapshotActive || param.args == null || param.args.length < 2) {
                        return;
                    }
                    Object winCtrl = sWindowBlurCtrl;
                    if (winCtrl == null) {
                        return;
                    }
                    try {
                        Object lazyView = XposedHelpers.getObjectField(winCtrl, "windowViewLazy");
                        if (lazyView == null) {
                            return;
                        }
                        Object viewObj = XposedHelpers.callMethod(lazyView, "get");
                        if (viewObj == null) {
                            return;
                        }
                        Object shadeRoot = XposedHelpers.callMethod(viewObj, "getViewRootImpl");
                        if (shadeRoot != null && shadeRoot == param.args[0]) {
                            param.args[1] = Integer.valueOf(0);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }
    }

    private static void hookBlendBlurController(ClassLoader cl) {
        int count = 0;

        Class<?> blendCls = XposedHelpers.findClassIfExists(CLS_BLEND_IMPL, cl);
        if (blendCls != null) {
            hookAllMethodsSafe(blendCls, "start", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    sBlendBlurCtrl = param.thisObject;
                    if (sSnapshotActive) {
                        disableBlendProvidersNow();
                    }
                }
            });
        }

        count += hookMethodSafe(cl, CLS_BLUR_PROVIDER, "setEnabled",
                boolean.class, forceArgWhen(0, Boolean.FALSE, COND_SNAPSHOT));
        count += hookMethodSafe(cl, CLS_BLUR_PROVIDER, "setPassBlur",
                boolean.class, forceArgWhen(0, Boolean.FALSE, COND_SNAPSHOT));
        count += hookMethodSafe(cl, CLS_BLUR_PROVIDER, "setBlurRatio",
                float.class, forceArgWhen(0, Float.valueOf(0f), COND_SNAPSHOT));
        count += hookMethodSafe(cl, CLS_BLUR_PROVIDER, "applyGlassBlurBlurRatio",
                skipWhen(COND_SNAPSHOT));
        count += hookMethodSafe(cl, CLS_BLUR_PROVIDER, "updateMaxRadius",
                int.class, int.class, int.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isSnapshotActive()) {
                            param.args[0] = Integer.valueOf(0);
                            param.args[1] = Integer.valueOf(0);
                            param.args[2] = Integer.valueOf(0);
                        }
                    }
                });

        count += hookMethodSafe(cl, CLS_BLEND_BG, "setEnabled",
                boolean.class, forceArgWhen(0, Boolean.FALSE, COND_SNAPSHOT));
        count += hookMethodSafe(cl, CLS_BLEND_BG, "applyBlendColors",
                skipWhen(COND_SNAPSHOT));

        count += hookMethodSafe(cl, CLS_BLEND_IMPL, "boostBlurEffect",
                boolean.class, forceArgWhen(0, Boolean.FALSE, COND_SNAPSHOT));
        count += hookMethodSafe(cl, CLS_BLEND_IMPL, "getSupportBoostBlur",
                returnConstWhen(Boolean.FALSE, COND_SNAPSHOT));

        sBlendHooks = count;
    }

    private static void hookRenderEffectEngine(final ClassLoader cl) {
        int count = 0;

        Class<?> helperCls = XposedHelpers.findClassIfExists(CLS_SCREENSHOT_HELPER, cl);
        if (helperCls != null) {
            try {
                XposedBridge.hookAllConstructors(helperCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sScreenshotHelper = param.thisObject;
                        syncStaticDebugFields(cl, sSnapshotActive);
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
        }

        count += hookMethodSafe(cl, CLS_SCREENSHOT_LAMBDA0, "invoke", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (isSnapshotActive()) {
                    param.setResult(null);
                }
            }
        });

        count += hookMethodSafe(cl, CLS_SOLID_LAMBDA0, "invoke", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    RenderEffect effect = null;
                    if (BAKED_RATIO > 0) {
                        effect = RenderEffect.createBlurEffect(
                                (float) BAKED_RATIO, (float) BAKED_RATIO, Shader.TileMode.CLAMP);
                    }
                    if (BAKED_SAT != 100 || BAKED_BRIGHT != 100 || BAKED_CONTRAST != 100) {
                        ColorMatrix cm = new ColorMatrix();
                        if (BAKED_SAT != 100) {
                            cm.setSaturation(BAKED_SAT / 100f);
                        }
                        if (BAKED_BRIGHT != 100 || BAKED_CONTRAST != 100) {
                            float c = BAKED_CONTRAST / 100f;
                            float b = (BAKED_BRIGHT - 100) / 100f * 255f;
                            float t = 128f * (1f - c) + b;
                            cm.postConcat(new ColorMatrix(new float[]{
                                    c, 0, 0, 0, t,
                                    0, c, 0, 0, t,
                                    0, 0, c, 0, t,
                                    0, 0, 0, 1, 0
                            }));
                        }
                        RenderEffect colorEffect = RenderEffect.createColorFilterEffect(
                                new ColorMatrixColorFilter(cm));
                        effect = (effect != null)
                                ? RenderEffect.createChainEffect(colorEffect, effect)
                                : colorEffect;
                    }
                    if (BAKED_DIM > 0) {
                        int alpha = Math.max(0, Math.min(255, Math.round(BAKED_DIM * 255f / 100f)));
                        int tint = (alpha << 24);
                        RenderEffect dimEffect = RenderEffect.createColorFilterEffect(
                                new BlendModeColorFilter(tint, BlendMode.SRC_ATOP));
                        effect = (effect != null)
                                ? RenderEffect.createChainEffect(dimEffect, effect)
                                : dimEffect;
                    }
                    if (effect != null) {
                        param.setResult(effect);
                    }
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        });

        sRenderEffectHooks = count;
    }

    private static void hookModalContainerBlur(ClassLoader cl) {
        sBlendHooks += hookMethodSafe(cl, CLS_SYSUI_BLUR_UTILS, "applyModalContainerBlur",
                float.class, View.class, forceArgWhen(0, Float.valueOf(0f), COND_QS_STATIC));
    }

    private static void hookPluginLoaders(ClassLoader cl) {
        Class<?> ctxWrapperCls = XposedHelpers.findClassIfExists(CLS_PLUGIN_CTX_WRAPPER, cl);
        if (ctxWrapperCls != null) {
            hookAllMethodsSafe(ctxWrapperCls, "getClassLoader", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object res = param.getResult();
                    if (res instanceof ClassLoader) {
                        maybeHookPlugin((ClassLoader) res);
                    }
                }
            });
        }

        Class<?> pluginFactoryCls = XposedHelpers.findClassIfExists(CLS_PLUGIN_FACTORY, cl);
        if (pluginFactoryCls != null) {
            XC_MethodHook classLoaderCapture = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object res = param.getResult();
                    if (res instanceof ClassLoader) {
                        maybeHookPlugin((ClassLoader) res);
                    }
                }
            };
            hookAllMethodsSafe(pluginFactoryCls, "createClassLoader", classLoaderCapture);
            hookAllMethodsSafe(pluginFactoryCls, "createPlugin", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object res = param.getResult();
                    if (res != null) {
                        maybeHookPlugin(res.getClass().getClassLoader());
                    }
                }
            });
        }

        Class<?> factoryCls = XposedHelpers.findClassIfExists(CLS_PLUGIN_INSTANCE_FACTORY, cl);
        if (factoryCls != null) {
            hookAllMethodsSafe(factoryCls, "create", new XC_MethodHook() {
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

        if (XposedHelpers.findClassIfExists("miui.systemui.util.MiBlurCompat", cl) == null) {
            return;
        }

        sPluginLoaded = true;
        int count = 0;

        String miBlurCompat = "miui.systemui.util.MiBlurCompat";
        count += hookMethodSafe(cl, miBlurCompat, "getBackgroundMaterialOpened",
                Context.class, returnConstWhen(Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, miBlurCompat, "getBackgroundMaterialOpened",
                Configuration.class, returnConstWhen(Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, miBlurCompat, "getBackgroundMaterialOpenedInDefaultTheme",
                Context.class, returnConstWhen(Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, miBlurCompat, "isForcePremiumBlurAvailable",
                Context.class, returnConstWhen(Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, miBlurCompat, "setMiViewBlurModeCompat",
                View.class, int.class, forceArgWhen(1, Integer.valueOf(0), COND_QS_STATIC));
        count += hookMethodSafe(cl, miBlurCompat, "setMiBackgroundBlurModeCompat",
                View.class, int.class, forceArgWhen(1, Integer.valueOf(0), COND_QS_STATIC));
        count += hookMethodSafe(cl, miBlurCompat, "setMiBackgroundBlurRadiusCompat",
                View.class, int.class, forceArgWhen(1, Integer.valueOf(0), COND_QS_STATIC));
        count += hookMethodSafe(cl, miBlurCompat, "setPassWindowBlurEnabledCompat",
                View.class, boolean.class, forceArgWhen(1, Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, miBlurCompat, "setForceEnablePassBlurCompat",
                View.class, boolean.class, forceArgWhen(1, Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, miBlurCompat, "setMixEffectEnabledCompat",
                View.class, boolean.class, forceArgWhen(1, Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, miBlurCompat, "setMiSelfBlurType",
                View.class, int.class, forceArgWhen(1, Integer.valueOf(0), COND_QS_STATIC));
        count += hookMethodSafe(cl, miBlurCompat, "setMiPassBlurFps",
                View.class, int.class, returnConstWhen(Boolean.FALSE, COND_QS_STATIC));

        String ccUtils = "miui.systemui.controlcenter.utils.ControlCenterUtils";
        count += hookMethodSafe(cl, ccUtils, "getBackgroundMaterialOpenedWithoutSuperPower",
                Context.class, returnConstWhen(Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, ccUtils, "getBionicsMaterial",
                Context.class, returnConstWhen(Boolean.FALSE, COND_QS_STATIC));

        String bgStyle = "miui.systemui.util.MiBackgroundStyle";
        count += hookMethodSafe(cl, bgStyle, "isBionicsActive",
                Context.class, returnConstWhen(Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, bgStyle, "isBionicsMode",
                returnConstWhen(Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, bgStyle, "isClassicMode",
                returnConstWhen(Boolean.TRUE, COND_QS_STATIC));
        count += hookMethodSafe(cl, bgStyle, "setBackgroundBlurRadius",
                View.class, int.class, int.class, int.class, skipWhen(COND_QS_STATIC));
        count += hookMethodSafe(cl, bgStyle, "setMiGlassBlurRadius",
                View.class, int.class, int.class, skipWhen(COND_QS_STATIC));
        count += hookMethodSafe(cl, bgStyle, "setMiGlassCompat",
                View.class, float[].class, skipWhen(COND_QS_STATIC));
        count += hookMethodSafe(cl, bgStyle, "setMiGlassSdfMaxSizeCompat",
                View.class, float.class, float.class, skipWhen(COND_QS_STATIC));
        count += hookMethodSafe(cl, bgStyle, "setMiBloomStrokeCompat",
                View.class, float[].class, skipWhen(COND_QS_STATIC));
        count += hookMethodSafe(cl, bgStyle, "setMiBackgroundBlurEnhanceFlagCompat",
                View.class, int.class, int.class, skipWhen(COND_QS_STATIC));
        count += hookMethodSafe(cl, bgStyle, "setMiViewMaterialType",
                View.class, int.class, forceArgWhen(1, Integer.valueOf(0), COND_QS_STATIC));
        count += hookAllMethodsSafe(XposedHelpers.findClassIfExists(bgStyle, cl),
                "enableBlurEnhanceFlag", skipWhen(COND_QS_STATIC));

        String blurUtils = "miui.systemui.util.BlurUtils";
        count += hookMethodSafe(cl, blurUtils, "isBlurDisabled",
                returnConstWhen(Boolean.TRUE, COND_QS_STATIC));
        count += hookMethodSafe(cl, blurUtils, "applyBlur",
                View.class, int.class, int.class, float.class, int.class, skipWhen(COND_QS_STATIC));
        count += hookAllMethodsSafe(XposedHelpers.findClassIfExists(blurUtils, cl),
                "setBackgroundBlur", skipWhen(COND_QS_STATIC));

        String blurUtilsExt = "miui.systemui.util.BlurUtilsExt";
        count += hookMethodSafe(cl, blurUtilsExt, "applyBlur",
                View.class, float.class, boolean.class, skipWhen(COND_QS_STATIC));

        String miuiBlurUtils = "miuix.core.util.MiuiBlurUtils";
        count += hookMethodSafe(cl, miuiBlurUtils, "isEnable",
                returnConstWhen(Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, miuiBlurUtils, "isEffectEnable",
                Context.class, returnConstWhen(Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, miuiBlurUtils, "setBackgroundBlurRadius",
                View.class, int.class, forceArgWhen(1, Integer.valueOf(0), COND_QS_STATIC));
        count += hookMethodSafe(cl, miuiBlurUtils, "setBackgroundBlurMode",
                View.class, int.class, forceArgWhen(1, Integer.valueOf(0), COND_QS_STATIC));
        count += hookMethodSafe(cl, miuiBlurUtils, "setViewBlurMode",
                View.class, int.class, forceArgWhen(1, Integer.valueOf(0), COND_QS_STATIC));
        count += hookMethodSafe(cl, miuiBlurUtils, "setPassWindowBlurEnabled",
                View.class, boolean.class, forceArgWhen(1, Boolean.FALSE, COND_QS_STATIC));
        count += hookAllMethodsSafe(XposedHelpers.findClassIfExists(miuiBlurUtils, cl),
                "setBackgroundBlur", forceArgWhen(1, Integer.valueOf(0), COND_QS_STATIC));
        count += hookMethodSafe(cl, miuiBlurUtils, "setMiGlassBlurRadius",
                View.class, int.class, int.class, returnConstWhen(Boolean.FALSE, COND_QS_STATIC));
        count += hookMethodSafe(cl, miuiBlurUtils, "setGlass",
                View.class, float[].class, returnConstWhen(Boolean.FALSE, COND_QS_STATIC));

        sPluginHooks = count;
        XposedBridge.log(TAG + "Hooked MIUISystemUIPlugin methods count=" + count);
    }

    private static int hookMethodSafe(ClassLoader cl, String clsName, String methodName, Object... typesAndCb) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(clsName, cl);
            if (cls == null) {
                XposedBridge.log(TAG + "Missing class: " + clsName);
                return 0;
            }
            XposedHelpers.findAndHookMethod(cls, methodName, typesAndCb);
            return 1;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hook " + clsName + "." + methodName + ": " + t);
            return 0;
        }
    }

    private static int hookAllMethodsSafe(Class<?> cls, String methodName, XC_MethodHook cb) {
        if (cls == null) {
            return 0;
        }
        try {
            Set<XC_MethodHook.Unhook> hooks = XposedBridge.hookAllMethods(cls, methodName, cb);
            return (hooks == null || hooks.isEmpty()) ? 0 : hooks.size();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hookAll " + cls.getName() + "." + methodName + ": " + t);
            return 0;
        }
    }

    private static XC_MethodHook forceArgWhen(final int index, final Object val, final Condition cond) {
        return new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (cond.test() && param.args != null && param.args.length > index) {
                    param.args[index] = val;
                }
            }
        };
    }

    private static XC_MethodHook returnConstWhen(final Object val, final Condition cond) {
        return new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (cond.test()) {
                    param.setResult(val);
                }
            }
        };
    }

    private static XC_MethodHook skipWhen(final Condition cond) {
        return new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (cond.test()) {
                    param.setResult(null);
                }
            }
        };
    }
}
