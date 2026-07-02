package com.duo2.flipfix;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * Surface Duo 2 "upright kills a screen / UI acts folded" fix.
 *
 * Root cause is a PHYSICAL sensing ambiguity, not a software bug we can threshold away:
 * the Duo's hinge angle is derived from the two half accelerometers. When the device is held
 * upright with the hinge axis vertical (gravity running straight down the spine), rotating one
 * half about that vertical axis does not change either accelerometer, so a flat-open device
 * (180 deg) and a folded-back device (360 deg) are indistinguishable. The sensor guesses, and
 * often guesses "folded" -> the shell collapses the layout to one screen / powers a screen off.
 *
 * We proved confidence is useless here: the identical false upright posture shows up at
 * confidence 0.5 AND 0.97, and genuine folds have landed both above and below any threshold.
 * The one thing that IS reliable is orientation: the ambiguity only happens when the hinge axis
 * is near-vertical, which in portrait means |accelY| ~= gravity (~9.5). When the device is
 * tilted/flat (|accelY| low) the hinge reading is trustworthy.
 *
 * Strategy: gate the single funnel PostureFilterImpl.firePostureEvent(Posture).
 *   - Non-single posture (open/dual/book/peek/closed): the device is open -> let it through and
 *     clear the "folded" latch (this restores dual layout).
 *   - Single posture (a fold) while ALREADY folded: keep it (you can hold a real fold upright).
 *   - Single posture while currently open, in the AMBIGUOUS regime (|accelY| >= UPRIGHT_ACCEL):
 *     drop it -- this is almost certainly the false upright flip.
 *   - Single posture while currently open, device tilted/flat (reliable regime): trust it and
 *     latch folded.
 *
 * Tradeoff: to deliberately fold the Duo you must not be holding it perfectly vertical at the
 * instant of the fold (tilt it a bit, as one naturally does while folding). Once folded it stays
 * folded at any angle. This is unavoidable given the sensing ambiguity above.
 */
public class HookMain implements IXposedHookLoadPackage {

    private static final String TARGET_PKG = "com.microsoft.surface.shell";
    private static final String FILTER_CLS =
            "com.microsoft.surface.shell.posturefilter.impl.PostureFilterImpl";
    private static final String POSTURE_CLS =
            "com.microsoft.surface.shell.posturefilter.Posture";

    // |accelYData| at/above this (gravity ~9.81) means the hinge axis is near-vertical and the
    // fold reading is ambiguous. ~8.5 is roughly within 30 deg of vertical.
    private static final float UPRIGHT_ACCEL = 8.5f;

    // Are we currently in a committed single-screen (folded) posture?
    private static boolean folded = false;

    @Override
    public void handleLoadPackage(final LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(FILTER_CLS, lpparam.classLoader,
                    "firePostureEvent", POSTURE_CLS, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                gate(param);
                            } catch (Throwable t) {
                                XposedBridge.log("Duo2FlipFix: gate error " + t);
                            }
                        }
                    });
            XposedBridge.log("Duo2FlipFix: hook installed on " + TARGET_PKG
                    + " (orientation gate, uprightAccel=" + UPRIGHT_ACCEL + ")");
        } catch (Throwable t) {
            XposedBridge.log("Duo2FlipFix: install failed: " + t);
        }
    }

    private static void gate(XC_MethodHook.MethodHookParam param) {
        Object posture = param.args[0];
        if (posture == null) {
            return;
        }
        boolean single = (Boolean) XposedHelpers.callMethod(posture, "isSinglePosture");
        if (!single) {
            folded = false; // device is open again
            return;         // let dual/open posture through
        }
        // Single-screen (fold) posture.
        if (folded) {
            return; // already folded; a real fold can be held upright
        }
        float accelY = ((Float) XposedHelpers.callMethod(posture, "getAccelYData")).floatValue();
        float hinge = ((Float) XposedHelpers.callMethod(posture, "getHingeAngleData")).floatValue();
        float conf = ((Float) XposedHelpers.callMethod(posture, "getConfidence")).floatValue();

        if (Math.abs(accelY) >= UPRIGHT_ACCEL) {
            // Ambiguous upright regime and currently open -> almost certainly a false flip.
            param.setResult(null);
            XposedBridge.log("Duo2FlipFix: DROPPED upright fold accelY=" + accelY
                    + " hinge=" + hinge + " conf=" + conf + " posture=" + posture);
            return;
        }
        // Device is tilted/flat -> hinge reading is reliable -> honor the fold.
        folded = true;
        XposedBridge.log("Duo2FlipFix: COMMIT fold (reliable orientation) accelY=" + accelY
                + " hinge=" + hinge + " conf=" + conf);
    }
}
