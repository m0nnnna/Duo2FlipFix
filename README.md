# Duo2FlipFix

An LSPosed / Xposed module that fixes the **Surface Duo 2 false-fold bug**: when the device is
held **open (dual-screen) but upright**, the shell often decides it has been folded shut, collapses
the UI to a single screen (the dock vanishes from one panel, everything shifts to the other) and can
power a screen off — even though both screens are open and facing you.

Confirmed on stock Android 12L (`2023.501.541`). The bug appears to be present across ROM versions,
including [Duo-DE](https://github.com/Archfx/duo-de) GSI builds, where it shows up in `duoPosture`
instead of the Microsoft shell.

**One APK covers both.** The module carries two independent hook variants and installs whichever
one matches the process it loads into: `com.microsoft.surface.shell` (stock Android) or
`com.thain.duo` (Duo-DE's duoPosture). If you're on Duo-DE, note the fix is also available baked
directly into a `duoPosture` fork so it survives reboot with no Xposed module at all — see
[duoPosture (flip-fix fork)](https://github.com/m0nnnna/duoPosture) and the writeup in
[duo2-de-fixes](https://github.com/m0nnnna/duo2-de-fixes). This module remains the right choice for
stock Android or if you'd rather not rebuild the ROM.

## Why this happens (and why it's hard)

The Duo 2 has no physical hinge encoder — the hinge angle is **computed from the two half
accelerometers**. When you hold the device with the hinge axis vertical (gravity running straight
down the spine), rotating one half about that vertical axis changes *neither* accelerometer. So a
flat-open device (180°) and a folded-back device (360°) are **physically indistinguishable** from
acceleration alone, and the sensor fusion sometimes reports "folded" when it isn't.

This also means **confidence is not a usable signal**: the exact same false upright posture has been
observed at confidence `0.5` and `0.97`, and genuine folds land on both sides of any threshold.

## What the fix does

The module hooks the posture funnel of whichever ROM it's running on —
`PostureFilterImpl.firePostureEvent(Posture)` in `com.microsoft.surface.shell` on stock Android, or
`PostureProcessorService.processPosture(Posture)` in `com.thain.duo` on Duo-DE — and gates
single-screen (fold) postures on **device orientation**, which *is* reliable:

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
3. In the LSPosed manager: **enable** the module and set its scope to **whichever posture process
   your ROM actually has** — `com.microsoft.surface.shell` on stock Android, or `com.thain.duo` on
   Duo-DE. (Scoping to both is harmless; only the one that's installed will ever load.) Reboot (or
   restart that process) so LSPosed injects the hook.
4. Verify in LSPosed logs — stock Android:
   `Duo2FlipFix: hook installed on com.microsoft.surface.shell (orientation gate, uprightAccel=8.5)`
   Duo-DE:
   `Duo2FlipFix: hook installed on com.thain.duo.PostureProcessorService.processPosture (orientation gate, uprightAccel=8.5)`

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

`UPRIGHT_ACCEL` in `src/com/duo2/flipfix/HookMain.java` (default `8.5`, out of ~9.81 g; set
independently in each variant — `StockShellGate` and `DuoDeGate`) sets how close to vertical counts
as the ambiguous zone. Higher = fewer folds suppressed (more false positives but easier vertical
folding); lower = more aggressive suppression.

## License

MIT — see [LICENSE](LICENSE).
