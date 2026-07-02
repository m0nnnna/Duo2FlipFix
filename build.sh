#!/usr/bin/env bash
# Build Duo2FlipFix.apk (Windows / Git Bash + Android SDK build-tools).
#
# Toolchain locations are resolved from env vars with sensible Windows defaults, so this script
# contains no absolute user paths. Override any of these if your setup differs:
#   JAVA_HOME          - a JDK (Android Studio ships one at "<ProgramFiles>/Android/Android Studio/jbr")
#   ANDROID_SDK_ROOT   - Android SDK location (default "<LocalAppData>/Android/Sdk")
#   BUILD_TOOLS        - build-tools version (default 36.0.0)
#   PLATFORM           - compile platform (default android-34)
# Requires (kept out of git, supply your own): xposed-api-82.jar in this dir, and a debug.keystore
# (any keystore; storepass/keypass "android", alias "d"). Generate one with:
#   keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
#           -alias d -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=duo2flipfix"
set -e
M="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"; cd "$M"

# Resolve Windows dirs regardless of env-var casing; fall back to the user profile.
PF="${PROGRAMFILES:-${ProgramFiles:-C:/Program Files}}"
LAD="${LOCALAPPDATA:-${LocalAppData:-$USERPROFILE/AppData/Local}}"
export JAVA_HOME="${JAVA_HOME:-$(cygpath -u "$PF")/Android/Android Studio/jbr}"
SDK="${ANDROID_SDK_ROOT:-$(cygpath -u "$LAD")/Android/Sdk}"
BUILD_TOOLS="${BUILD_TOOLS:-36.0.0}"
PLATFORM="${PLATFORM:-android-34}"

JAVAC="$JAVA_HOME/bin/javac.exe"; JAR="$JAVA_HOME/bin/jar.exe"
BT="$SDK/build-tools/$BUILD_TOOLS"
ANDJAR_W=$(cygpath -w "$SDK/platforms/$PLATFORM/android.jar")
XP_W=$(cygpath -w "$M/xposed-api-82.jar")

rm -rf build; mkdir -p build/classes build/stage/assets
"$JAVAC" -source 8 -target 8 -cp "$ANDJAR_W;$XP_W" -d build/classes src/com/duo2/flipfix/HookMain.java 2>/dev/null
"$JAR" cf build/classes.jar -C build/classes .
"$BT/d8.bat" --min-api 30 --lib "$ANDJAR_W" --output build "$(cygpath -w "$M/build/classes.jar")" >/dev/null 2>&1
"$BT/aapt2.exe" link -I "$ANDJAR_W" --manifest AndroidManifest.xml --min-sdk-version 30 --target-sdk-version 32 -o build/base.apk
cp build/classes.dex build/stage/; cp assets/xposed_init build/stage/assets/
( cd build/stage && "$JAR" uf "$(cygpath -w "$M/build/base.apk")" classes.dex assets/xposed_init )
"$BT/zipalign.exe" -f -p 4 build/base.apk build/aligned.apk
"$BT/apksigner.bat" sign --ks "$M/debug.keystore" --ks-pass pass:android --key-pass pass:android --min-sdk-version 30 --out build/Duo2FlipFix.apk build/aligned.apk 2>/dev/null
echo "BUILT: $(ls -la build/Duo2FlipFix.apk | awk '{print $5}') bytes"
