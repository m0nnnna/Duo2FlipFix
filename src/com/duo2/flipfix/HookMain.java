package com.duo2.flipfix;

import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * Surface Duo 2 "upright kills a screen / UI acts folded" fix.
 *
 * Root cause is a PHYSICAL sensing ambiguity, not a software bug we can threshold away: the
 * Duo's hinge angle is derived from the two half accelerometers. When the device is held upright
 * with the hinge axis vertical (gravity running straight down the spine), rotating one half about
 * that vertical axis does not change either accelerometer, so a flat-open device (180 deg) and a
 * folded-back device (360 deg) are indistinguishable. The sensor guesses, and often guesses
 * "folded" -> the posture stack collapses the layout to one screen / powers a screen off.
 *
 * We proved confidence is useless here: the identical false upright posture shows up at
 * confidence 0.5 AND 0.97, and genuine folds have landed both above and below any threshold. The
 * one thing that IS reliable is orientation: the ambiguity only happens when the hinge axis is
 * near-vertical, which in portrait means |accelY| ~= gravity (~9.5). When the device is
 * tilted/flat (|accelY| low) the hinge reading is trustworthy.
 *
 * Tradeoff (unavoidable given the physical ambiguity above): to deliberately fold the Duo you
 * must not be holding it perfectly vertical at the instant of the fold (tilt it a bit, as one
 * naturally does while folding). Once folded it stays folded at any angle.
 *
 * The posture funnel this needs to gate differs by ROM, so this module carries two independent
 * variants and installs whichever one matches the process it's loaded into -- a single APK works
 * on both:
 *   - Stock Android (Microsoft shell): {@link StockShellGate}, hooks
 *     com.microsoft.surface.shell's PostureFilterImpl.firePostureEvent(Posture).
 *   - Duo-DE GSI (duoPosture): {@link DuoDeGate}, hooks
 *     com.thain.duo.PostureProcessorService.processPosture(Posture). duoPosture doesn't run its
 *     own accelerometer listener, so this variant registers one itself.
 */
public class HookMain implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(final LoadPackageParam lpparam) {
        if (StockShellGate.TARGET_PKG.equals(lpparam.packageName)) {
            StockShellGate.install(lpparam);
        } else if (DuoDeGate.TARGET_PKG.equals(lpparam.packageName)) {
            DuoDeGate.install(lpparam);
        }
    }

    /** Stock Android / Microsoft shell variant. */
    private static final class StockShellGate {
        static final String TARGET_PKG = "com.microsoft.surface.shell";
        private static final String FILTER_CLS =
                "com.microsoft.surface.shell.posturefilter.impl.PostureFilterImpl";
        private static final String POSTURE_CLS =
                "com.microsoft.surface.shell.posturefilter.Posture";

        // |accelYData| at/above this (gravity ~9.81) means the hinge axis is near-vertical and
        // the fold reading is ambiguous. ~8.5 is roughly within 30 deg of vertical.
        private static final float UPRIGHT_ACCEL = 8.5f;

        // Are we currently in a committed single-screen (folded) posture?
        private static boolean folded = false;

        static void install(LoadPackageParam lpparam) {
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

    /**
     * Duo-DE GSI variant. duoPosture (com.thain.duo) replaces the Microsoft shell entirely, so we
     * hook its equivalent funnel instead: PostureProcessorService.processPosture(Posture). Unlike
     * the stock shell, duoPosture registers no accelerometer of its own, so this variant grabs one
     * off the service's SensorManager. We also keep our own "folded" latch rather than reading the
     * service's currentPosture field, because duoPosture updates currentPosture to the incoming
     * value BEFORE calling processPosture.
     */
    private static final class DuoDeGate {
        static final String TARGET_PKG = "com.thain.duo";
        private static final String SVC_CLS = "com.thain.duo.PostureProcessorService";
        private static final String POSTURE_CLS = "com.thain.duo.PostureProcessorService$Posture";

        private static final float UPRIGHT_ACCEL = 8.5f;

        private static volatile float accelY = 0f;
        private static volatile boolean haveAccel = false;
        private static boolean accelRegistered = false;
        private static boolean folded = false;

        /** PSValue names that correspond to a single physical panel (a fold). */
        private static boolean isSingleScreen(String psName) {
            if (psName == null) return false;
            return psName.equals("FlipPRight") || psName.equals("FlipLRight")
                || psName.equals("FlipPLeft") || psName.equals("FlipLLeft")
                || psName.equals("BrochureRight") || psName.equals("BrochureLeft");
        }

        static void install(LoadPackageParam lpparam) {
            try {
                XposedHelpers.findAndHookMethod(SVC_CLS, lpparam.classLoader,
                        "processPosture", POSTURE_CLS, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    gate(param);
                                } catch (Throwable t) {
                                    XposedBridge.log("Duo2FlipFix: gate error " + t);
                                }
                            }
                        });
                XposedBridge.log("Duo2FlipFix: hook installed on " + SVC_CLS
                        + ".processPosture (orientation gate, uprightAccel=" + UPRIGHT_ACCEL + ")");
            } catch (Throwable t) {
                XposedBridge.log("Duo2FlipFix: install failed: " + t);
            }
        }

        /** Read the PSValue enum name out of a Posture wrapper. */
        private static String postureName(Object posture) {
            if (posture == null) return null;
            Object psv = XposedHelpers.callMethod(posture, "getPosture");
            return (psv == null) ? null : ((Enum<?>) psv).name();
        }

        /** Register our own accelerometer once, reusing the service's SensorManager. */
        private static void ensureAccel(Object svc) {
            if (accelRegistered) return;
            accelRegistered = true;
            try {
                SensorManager sm = (SensorManager) XposedHelpers.getObjectField(svc, "sensorManager");
                if (sm == null) {
                    XposedBridge.log("Duo2FlipFix: no sensorManager on service");
                    return;
                }
                Sensor accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                if (accel == null) {
                    XposedBridge.log("Duo2FlipFix: no default accelerometer");
                    return;
                }
                sm.registerListener(new SensorEventListener() {
                    @Override public void onSensorChanged(SensorEvent e) {
                        accelY = e.values[1];
                        haveAccel = true;
                    }
                    @Override public void onAccuracyChanged(Sensor s, int a) { }
                }, accel, SensorManager.SENSOR_DELAY_UI);
                XposedBridge.log("Duo2FlipFix: accelerometer registered (orientation gate armed)");
            } catch (Throwable t) {
                XposedBridge.log("Duo2FlipFix: accel register error " + t);
            }
        }

        private static void gate(XC_MethodHook.MethodHookParam param) {
            Object svc = param.thisObject;
            ensureAccel(svc);

            String name = postureName(param.args[0]);
            if (name == null) {
                return;
            }
            if (!isSingleScreen(name)) {
                folded = false;   // device is open again
                return;           // let dual/open posture through
            }
            // Single-screen (fold) posture requested.
            if (folded) {
                return;           // already folded; a real fold can be held upright
            }
            if (!haveAccel) {
                return;           // no accel reading yet -> don't suppress
            }
            if (Math.abs(accelY) >= UPRIGHT_ACCEL) {
                // Ambiguous upright regime and currently open -> almost certainly a false flip.
                param.setResult(null);
                XposedBridge.log("Duo2FlipFix: DROPPED upright fold " + name + " accelY=" + accelY);
                return;
            }
            // Device is tilted/flat -> hinge reading is reliable -> honor the fold.
            folded = true;
            XposedBridge.log("Duo2FlipFix: COMMIT fold " + name + " (reliable orientation) accelY=" + accelY);
        }
    }
}
