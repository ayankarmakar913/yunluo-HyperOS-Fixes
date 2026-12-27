package org.matrix.vector.fix;

import android.util.Log;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * Runtime fix injected into Vector's framework/vector.dex.
 * Copies Resources.mCallbacks (ResourcesManager$UpdateHandler) to cloned XResources
 * before completing MethodHookParam.setResult(xRes), preventing dropped asset loaders
 * on MIUI/HyperOS devices.
 */
public final class XResourcesCallbacksFix {
    private static final String TAG = "VectorLegacyBridge";

    private XResourcesCallbacksFix() {}

    public static void applyResultAndCallbacks(XC_MethodHook.MethodHookParam param, Object xRes) {
        if (param == null) {
            return;
        }
        try {
            Object origRes = param.getResult();
            if (origRes != null && xRes != null) {
                Object origCallbacks = XposedHelpers.getObjectField(origRes, "mCallbacks");
                if (origCallbacks != null && XposedHelpers.getObjectField(xRes, "mCallbacks") == null) {
                    XposedHelpers.setObjectField(xRes, "mCallbacks", origCallbacks);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to propagate mCallbacks to XResources", t);
        }
        param.setResult(xRes);
    }
}
