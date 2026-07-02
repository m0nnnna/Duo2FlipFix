# Duo2FlipFix

An LSPosed / Xposed module that fixes the **Surface Duo 2 false-fold bug**: when the device is
held **open (dual-screen) but upright**, the shell often decides it has been folded shut, collapses
the UI to a single screen (the dock vanishes from one panel, everything shifts to the other) and can
power a screen off — even though both screens are open and facing you.

Confirmed on stock Android 12L (`2023.501.541`). The bug appears to be present across ROM versions.

## Why this happens (and why it's hard)

The Duo 2 has no physical hinge encoder — the hinge angle is **computed from the two half
accelerometers**. When you hold the device with the hinge axis vertical (gravity running straight
down the spine), rotating one half about that vertical axis changes *neither* accelerometer. So a
flat-open device (180°) and a folded-back device (360°) are **physically indistinguishable** from
acceleration alone, and the sensor fusion sometimes reports "folded" when it isn't.

This also means **confidence is not a usable signal**: the exact same false upright posture has been
observed at confidence `0.5` and `0.97`, and genuine folds land on both sides of any threshold.

## What the fix does

The module hooks `PostureFilterImpl.firePostureEvent(Posture)` in `com.microsoft.surface.shell`
and gates single-screen (fold) postures on **device orientation**, which *is* reliable:

- Open / dual / book / peek / closed posture → let through (this restores dual layout).
- A fold posture while the device is **near-vertical** (`|accelY| ≥ 8.5`, the ambiguous zone) **and
  currently open** → **drop it** (almost certainly the false flip).
- A fold posture while the device is **tilted / flat** (accelerometer reliable) → honor it.
- Once genuinely folded, it stays folded at any angle.

**Tradeoff (unavoidable):** to fold the device you must not be holding it *perfectly* vertical at the
instant you fold — tilt it slightly, as you naturally do. At true vertical there is simply no sensor
signal that distinguishes a fold from an open device. A fuller fix would require gyroscope
fold-motion fusion.

## Install

1. Root with Magisk, enable **Zygisk**, and install **LSPosed** (Zygisk flavor). Reboot.
2. `adb install Duo2FlipFix.apk` (a prebuilt APK is included; or build your own — see below).
3. In the LSPosed manager: **enable** the module and set its **scope to `com.microsoft.surface.shell`
   only**. Reboot (or restart the shell) so LSPosed injects the hook.
4. Verify in LSPosed logs:
   `Duo2FlipFix: hook installed on com.microsoft.surface.shell (orientation gate, uprightAccel=8.5)`

## Build

Windows + Git Bash + Android SDK build-tools. You must supply two files (kept out of git):

- `xposed-api-82.jar` in the project root (the Xposed API used to compile against).
- `debug.keystore` — any keystore; the script expects storepass/keypass `android`, alias `d`:
  ```
  keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
          -alias d -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=duo2flipfix"
  ```

Then:
```
bash build.sh
```
Toolchain paths are auto-detected (override `JAVA_HOME`, `ANDROID_SDK_ROOT`, `BUILD_TOOLS`,
`PLATFORM` if yours differ). Output: `build/Duo2FlipFix.apk`.

## Tuning

`UPRIGHT_ACCEL` in `src/com/duo2/flipfix/HookMain.java` (default `8.5`, out of ~9.81 g) sets how close
to vertical counts as the ambiguous zone. Higher = fewer folds suppressed (more false positives but
easier vertical folding); lower = more aggressive suppression.

## License

MIT — see [LICENSE](LICENSE).
