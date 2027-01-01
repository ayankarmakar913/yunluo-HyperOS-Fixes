package com.ayankarmakar913.a2dpsettingshook;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class BtAdvancedSettingsHook implements IXposedHookLoadPackage {
    private static final String TARGET_PKG = "com.android.settings";
    private static final String FRAG_CLASS = "com.android.settings.bluetooth.BluetoothAdvancedSettings";

    private static final String KEY_CATEGORY = "a2dp_yunluo_category";
    private static final String KEY_MODE = "a2dp_yunluo_mode";
    private static final String KEY_ALWAYS_SCAN = "a2dp_yunluo_always_scan";

    private static final String GLOBAL_MODE = "a2dp_sink_yunluo_mode";
    private static final String GLOBAL_SEARCHABLE = "a2dp_sink_yunluo_searchable";
    private static final String GLOBAL_BUSY = "a2dp_sink_yunluo_busy";
    private static final String GLOBAL_CMD = "a2dp_sink_yunluo_cmd";

    private static final String EXTRA_STATE_KEY = "a2dp_yunluo_ui_state";
    private static final CharSequence[] MODE_ENTRIES = new CharSequence[]{"Output", "Input", "Dual"};
    private static final CharSequence[] MODE_VALUES = new CharSequence[]{"source", "sink", "concurrent"};

    private Class<?> prefCatClass;
    private Class<?> dropDownClass;
    private Class<?> switchPrefClass;
    private Class<?> prefChangeListenerIface;

    private static final class FragmentState {
        final Object fragment;
        final ContentResolver resolver;
        final Handler mainHandler;
        Object categoryPref;
        Object modePref;
        Object scanPref;
        ContentObserver observer;
        boolean updatingUi;
        boolean registered;

        FragmentState(Object fragment, ContentResolver resolver) {
            this.fragment = fragment;
            this.resolver = resolver;
            this.mainHandler = new Handler(Looper.getMainLooper());
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        try {
            ClassLoader cl = lpparam.classLoader;
            Class<?> fragClass = XposedHelpers.findClassIfExists(FRAG_CLASS, cl);
            if (fragClass == null) {
                return;
            }

            prefCatClass = XposedHelpers.findClassIfExists(
                    "com.android.settingslib.miuisettings.preference.PreferenceCategory", cl);
            if (prefCatClass == null) {
                prefCatClass = XposedHelpers.findClassIfExists("androidx.preference.PreferenceCategory", cl);
            }
            dropDownClass = XposedHelpers.findClassIfExists(
                    "com.android.settingslib.miuisettings.preference.miuix.DropDownPreference", cl);
            if (dropDownClass == null) {
                dropDownClass = XposedHelpers.findClassIfExists("miuix.preference.DropDownPreference", cl);
            }
            switchPrefClass = XposedHelpers.findClassIfExists(
                    "com.android.settingslib.miuisettings.preference.SwitchPreference", cl);
            if (switchPrefClass == null) {
                switchPrefClass = XposedHelpers.findClassIfExists("androidx.preference.SwitchPreference", cl);
            }
            prefChangeListenerIface = XposedHelpers.findClassIfExists(
                    "androidx.preference.Preference$OnPreferenceChangeListener", cl);

            if (prefCatClass == null || dropDownClass == null || switchPrefClass == null
                    || prefChangeListenerIface == null) {
                XposedBridge.log("[A2dpSettingsHook] missing preference classes, skipping");
                return;
            }

            XposedHelpers.findAndHookMethod(fragClass, "onCreate", Bundle.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        FragmentState st = ensureUi(param.thisObject);
                        if (st != null) {
                            syncUiFromGlobal(st);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(t);
                    }
                }
            });

            XposedHelpers.findAndHookMethod(fragClass, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        FragmentState st = ensureUi(param.thisObject);
                        if (st != null) {
                            registerObserver(st);
                            syncUiFromGlobal(st);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(t);
                    }
                }
            });

            XposedHelpers.findAndHookMethod(fragClass, "onPause", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object obj = XposedHelpers.getAdditionalInstanceField(param.thisObject, EXTRA_STATE_KEY);
                        if (obj instanceof FragmentState) {
                            unregisterObserver((FragmentState) obj);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(t);
                    }
                }
            });

            XposedBridge.log("[A2dpSettingsHook] active in " + lpparam.processName);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private FragmentState ensureUi(Object fragment) throws Throwable {
        Object screen = XposedHelpers.callMethod(fragment, "getPreferenceScreen");
        if (screen == null) {
            return null;
        }
        Context prefCtx = resolveContext(fragment);
        if (prefCtx == null) {
            return null;
        }
        ContentResolver resolver = prefCtx.getContentResolver();
        if (resolver == null) {
            return null;
        }

        Object existingState = XposedHelpers.getAdditionalInstanceField(fragment, EXTRA_STATE_KEY);
        FragmentState st = (existingState instanceof FragmentState)
                ? (FragmentState) existingState
                : new FragmentState(fragment, resolver);

        Object existingCat = XposedHelpers.callMethod(screen, "findPreference", KEY_CATEGORY);
        if (existingCat != null) {
            st.categoryPref = existingCat;
            st.modePref = XposedHelpers.callMethod(existingCat, "findPreference", KEY_MODE);
            st.scanPref = XposedHelpers.callMethod(existingCat, "findPreference", KEY_ALWAYS_SCAN);
            if (st.modePref != null && st.scanPref != null) {
                XposedHelpers.setAdditionalInstanceField(fragment, EXTRA_STATE_KEY, st);
                return st;
            }
        }

        Object cat = prefCatClass.getConstructor(Context.class).newInstance(prefCtx);
        XposedHelpers.callMethod(cat, "setKey", KEY_CATEGORY);
        XposedHelpers.callMethod(cat, "setTitle", "A2DP");
        XposedHelpers.callMethod(cat, "setOrder", 100);
        XposedHelpers.callMethod(screen, "addPreference", cat);

        Object modePref = createDropDown(prefCtx);
        XposedHelpers.callMethod(modePref, "setKey", KEY_MODE);
        XposedHelpers.callMethod(modePref, "setTitle", "Bluetooth modes");
        XposedHelpers.callMethod(modePref, "setPersistent", Boolean.FALSE);
        XposedHelpers.callMethod(modePref, "setOrder", 1);
        XposedHelpers.callMethod(modePref, "setEntries", (Object) MODE_ENTRIES);
        XposedHelpers.callMethod(modePref, "setEntryValues", (Object) MODE_VALUES);
        XposedHelpers.callMethod(modePref, "setOnPreferenceChangeListener", makeModeListener(st));

        Object scanPref = switchPrefClass.getConstructor(Context.class).newInstance(prefCtx);
        XposedHelpers.callMethod(scanPref, "setKey", KEY_ALWAYS_SCAN);
        XposedHelpers.callMethod(scanPref, "setTitle", "Always discoverable");
        XposedHelpers.callMethod(scanPref, "setPersistent", Boolean.FALSE);
        XposedHelpers.callMethod(scanPref, "setOrder", 2);
        XposedHelpers.callMethod(scanPref, "setOnPreferenceChangeListener", makeScanListener(st));

        XposedHelpers.callMethod(cat, "addPreference", modePref);
        XposedHelpers.callMethod(cat, "addPreference", scanPref);

        st.categoryPref = cat;
        st.modePref = modePref;
        st.scanPref = scanPref;
        XposedHelpers.setAdditionalInstanceField(fragment, EXTRA_STATE_KEY, st);
        return st;
    }

    private Object createDropDown(Context ctx) throws Throwable {
        try {
            Constructor<?> c = dropDownClass.getConstructor(Context.class);
            return c.newInstance(ctx);
        } catch (NoSuchMethodException e) {
            Class<?> miuixDd = XposedHelpers.findClassIfExists(
                    "miuix.preference.DropDownPreference", dropDownClass.getClassLoader());
            if (miuixDd != null) {
                return miuixDd.getConstructor(Context.class).newInstance(ctx);
            }
            throw e;
        }
    }

    private Object makeModeListener(final FragmentState st) {
        ClassLoader cl = prefChangeListenerIface.getClassLoader();
        return Proxy.newProxyInstance(cl, new Class<?>[]{prefChangeListenerIface}, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                if (!"onPreferenceChange".equals(method.getName())) {
                    return null;
                }
                if (st.updatingUi) {
                    return Boolean.TRUE;
                }
                try {
                    String busy = safeGlobal(st.resolver, GLOBAL_BUSY);
                    if ("1".equals(busy)) {
                        return Boolean.FALSE;
                    }
                    String target = (args != null && args.length > 1 && args[1] != null)
                            ? String.valueOf(args[1]).trim().toLowerCase()
                            : "";
                    if (!"source".equals(target) && !"sink".equals(target) && !"concurrent".equals(target)) {
                        return Boolean.FALSE;
                    }
                    String cur = normalizeMode(safeGlobal(st.resolver, GLOBAL_MODE));
                    if (target.equals(cur)) {
                        return Boolean.FALSE;
                    }
                    Settings.Global.putString(st.resolver, GLOBAL_BUSY, "1");
                    Settings.Global.putString(st.resolver, GLOBAL_CMD, "mode:" + target);
                    syncUiFromGlobal(st);
                    return Boolean.TRUE;
                } catch (Throwable t) {
                    XposedBridge.log(t);
                    return Boolean.FALSE;
                }
            }
        });
    }

    private Object makeScanListener(final FragmentState st) {
        ClassLoader cl = prefChangeListenerIface.getClassLoader();
        return Proxy.newProxyInstance(cl, new Class<?>[]{prefChangeListenerIface}, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                if (!"onPreferenceChange".equals(method.getName())) {
                    return null;
                }
                if (st.updatingUi) {
                    return Boolean.TRUE;
                }
                try {
                    String busy = safeGlobal(st.resolver, GLOBAL_BUSY);
                    String curMode = normalizeMode(safeGlobal(st.resolver, GLOBAL_MODE));
                    if ("1".equals(busy) || "source".equals(curMode) || curMode.isEmpty()) {
                        return Boolean.FALSE;
                    }
                    boolean on = args != null && args.length > 1 && Boolean.TRUE.equals(args[1]);
                    Settings.Global.putString(st.resolver, GLOBAL_SEARCHABLE, on ? "1" : "0");
                    Settings.Global.putString(st.resolver, GLOBAL_CMD, on ? "searchable:on" : "searchable:off");
                    return Boolean.TRUE;
                } catch (Throwable t) {
                    XposedBridge.log(t);
                    return Boolean.FALSE;
                }
            }
        });
    }

    private void registerObserver(final FragmentState st) {
        if (st.registered) {
            return;
        }
        if (st.observer == null) {
            st.observer = new ContentObserver(st.mainHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    st.mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            syncUiFromGlobal(st);
                        }
                    });
                }

                @Override
                public void onChange(boolean selfChange, Uri uri) {
                    onChange(selfChange);
                }
            };
        }
        registerUri(st.resolver, Settings.Global.getUriFor(GLOBAL_MODE), st.observer);
        registerUri(st.resolver, Settings.Global.getUriFor(GLOBAL_SEARCHABLE), st.observer);
        registerUri(st.resolver, Settings.Global.getUriFor(GLOBAL_BUSY), st.observer);
        st.registered = true;
    }

    private void unregisterObserver(FragmentState st) {
        if (!st.registered || st.observer == null) {
            return;
        }
        try {
            st.resolver.unregisterContentObserver(st.observer);
        } catch (Throwable ignored) {
        }
        st.registered = false;
    }

    private void syncUiFromGlobal(FragmentState st) {
        if (st.modePref == null || st.scanPref == null) {
            return;
        }
        String mode = normalizeMode(safeGlobal(st.resolver, GLOBAL_MODE));
        String searchable = safeGlobal(st.resolver, GLOBAL_SEARCHABLE);
        boolean busy = "1".equals(safeGlobal(st.resolver, GLOBAL_BUSY));

        st.updatingUi = true;
        try {
            if (mode.isEmpty()) {
                XposedHelpers.callMethod(st.modePref, "setEnabled", Boolean.FALSE);
                XposedHelpers.callMethod(st.modePref, "setSummary", (CharSequence) "Backend not active");
                XposedHelpers.callMethod(st.scanPref, "setVisible", Boolean.FALSE);
                XposedHelpers.callMethod(st.scanPref, "setChecked", Boolean.FALSE);
                return;
            }

            XposedHelpers.callMethod(st.modePref, "setValue", mode);
            boolean canScan = !"source".equals(mode);
            XposedHelpers.callMethod(st.scanPref, "setVisible", Boolean.valueOf(canScan));
            XposedHelpers.callMethod(st.scanPref, "setChecked", Boolean.valueOf(canScan && "1".equals(searchable)));

            if (busy) {
                XposedHelpers.callMethod(st.modePref, "setEnabled", Boolean.FALSE);
                XposedHelpers.callMethod(st.modePref, "setSummary", (CharSequence) "Switching...");
                XposedHelpers.callMethod(st.scanPref, "setEnabled", Boolean.FALSE);
                XposedHelpers.callMethod(st.scanPref, "setSummary", (CharSequence) null);
            } else {
                XposedHelpers.callMethod(st.modePref, "setEnabled", Boolean.TRUE);
                XposedHelpers.callMethod(st.modePref, "setSummary", (CharSequence) null);
                XposedHelpers.callMethod(st.scanPref, "setEnabled", Boolean.valueOf(canScan));
                XposedHelpers.callMethod(st.scanPref, "setSummary", (CharSequence) null);
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        } finally {
            st.updatingUi = false;
        }
    }

    private static Context resolveContext(Object fragment) {
        try {
            Object c = XposedHelpers.callMethod(fragment, "getPrefContext");
            if (c instanceof Context) {
                return (Context) c;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object c = XposedHelpers.callMethod(fragment, "getContext");
            if (c instanceof Context) {
                return (Context) c;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void registerUri(ContentResolver cr, Uri uri, ContentObserver obs) {
        if (uri != null) {
            cr.registerContentObserver(uri, false, obs);
        }
    }

    private static String safeGlobal(ContentResolver cr, String key) {
        try {
            String v = Settings.Global.getString(cr, key);
            return v == null ? "" : v.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String normalizeMode(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim().toLowerCase();
        if ("source".equals(s) || "sink".equals(s) || "concurrent".equals(s)) {
            return s;
        }
        return "";
    }
}
