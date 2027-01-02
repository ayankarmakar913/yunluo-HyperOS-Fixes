package io.github.yunluo.hyperosfixes;

import com.ayankarmakar913.a2dpsettingshook.BtAdvancedSettingsHook;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import io.github.yunluo.a2dpdualxorgate.DualXorGateHook;
import io.github.yunluo.a2dpsinkmultisource.A2dpSinkMultiSourceHook;
import io.github.yunluo.aptxsinkexp.AptxSinkExpHook;

/**
 * Single unified LSPosed/Vector entry point for Yunluo HyperOS 4 Fixes.
 * Dispatches isolated hooks by package with zero cross-hook interference:
 *  - com.android.systemui: Bluetooth Big Tile + Snapshot Blur (v3.1.0)
 *  - com.android.settings: A2DP Output/Input/Dual + Always discoverable controls
 *  - com.android.bluetooth: HD A2DP Sink codecs + Multi-source switcher + Dual mode XOR gate
 */
public final class XposedEntry implements IXposedHookLoadPackage {
    private static final String TAG = "[YunluoHyperOSFixes] ";
    private static final String PKG_SYSUI = "com.android.systemui";
    private static final String PKG_SETTINGS = "com.android.settings";
    private static final String PKG_BLUETOOTH = "com.android.bluetooth";

    private final io.github.yunluo.btbigtile.HookInit mBtBigTile =
            new io.github.yunluo.btbigtile.HookInit();
    private final io.github.yunluo.snapshotblur.HookInit mSnapshotBlur =
            new io.github.yunluo.snapshotblur.HookInit();
    private final BtAdvancedSettingsHook mA2dpSettings =
            new BtAdvancedSettingsHook();
    private final AptxSinkExpHook mHdSinkCodecs =
            new AptxSinkExpHook();
    private final A2dpSinkMultiSourceHook mA2dpMultiSource =
            new A2dpSinkMultiSourceHook();
    private final DualXorGateHook mDualXorGate =
            new DualXorGateHook();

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
        } else if (PKG_BLUETOOTH.equals(lpparam.packageName)) {
            try {
                mHdSinkCodecs.handleLoadPackage(lpparam);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "hdsinkcodecs init error: " + t);
            }
            try {
                mA2dpMultiSource.handleLoadPackage(lpparam);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "a2dpmultisource init error: " + t);
            }
            try {
                mDualXorGate.handleLoadPackage(lpparam);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "dualxorgate init error: " + t);
            }
        }
    }
}
