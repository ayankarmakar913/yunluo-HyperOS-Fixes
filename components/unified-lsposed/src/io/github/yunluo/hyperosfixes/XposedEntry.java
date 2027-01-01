package io.github.yunluo.hyperosfixes;

import com.ayankarmakar913.a2dpsettingshook.BtAdvancedSettingsHook;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Single unified LSPosed/Vector entry point for Yunluo HyperOS 4 Fixes.
 * Dispatches isolated hooks by package with zero cross-hook interference:
 *  - com.android.systemui: Bluetooth Big Tile + Snapshot Blur (v3.1.0)
 *  - com.android.settings: A2DP Output/Input/Dual + Always discoverable controls
 */
public final class XposedEntry implements IXposedHookLoadPackage {
    private static final String TAG = "[YunluoHyperOSFixes] ";
    private static final String PKG_SYSUI = "com.android.systemui";
    private static final String PKG_SETTINGS = "com.android.settings";

    private final io.github.yunluo.btbigtile.HookInit mBtBigTile =
            new io.github.yunluo.btbigtile.HookInit();
    private final io.github.yunluo.snapshotblur.HookInit mSnapshotBlur =
            new io.github.yunluo.snapshotblur.HookInit();
    private final BtAdvancedSettingsHook mA2dpSettings =
            new BtAdvancedSettingsHook();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) {
            return;
        }
        if (PKG_SYSUI.equals(lpparam.packageName)) {
            try {
                mBtBigTile.handleLoadPackage(lpparam);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "btbigtile init error: " + t);
            }
            try {
                mSnapshotBlur.handleLoadPackage(lpparam);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "snapshotblur init error: " + t);
            }
        } else if (PKG_SETTINGS.equals(lpparam.packageName)) {
            try {
                mA2dpSettings.handleLoadPackage(lpparam);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "a2dpsettings init error: " + t);
            }
        }
    }
}
