#!/usr/bin/env bash
#
# Cross-compiles PJSIP (pjsua2) + openh264 for Android arm64-v8a and vendors the resulting
# native libraries and generated Java wrapper into the app.
#
# Outputs (committed into the repo):
#   app/src/main/jniLibs/arm64-v8a/{libpjsua2.so,libc++_shared.so,libopenh264.so}
#   app/src/main/java/org/pjsip/pjsua2/*.java        (SWIG-generated wrapper)
#   app/src/main/java/org/pjsip/PjCamera*.java        (JNI video helpers)
#
# Prerequisites: Android NDK, system `swig` (>=4), a JDK (Android Studio's JBR works), git, make.
#
# This script is idempotent-ish: it clones into $WORK if missing and rebuilds in place.
set -euo pipefail

# --- Configuration (override via environment) --------------------------------
WORK="${WORK:-$HOME/pjsip-build}"
NDK="${ANDROID_NDK_ROOT:-$HOME/Android/Sdk/ndk/30.0.14904198}"
API="${APP_PLATFORM:-android-29}"
ABI="arm64-v8a"
JAVA_HOME="${JAVA_HOME:-/opt/android-studio/jbr}"
PJ_TAG="${PJ_TAG:-2.16}"
OPENH264_TAG="${OPENH264_TAG:-v2.4.1}"

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_MAIN="$REPO_ROOT/app/src/main"

export ANDROID_NDK_ROOT="$NDK"
export APP_PLATFORM="$API"
export TARGET_ABI="$ABI"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

mkdir -p "$WORK"
cd "$WORK"

# --- 1. openh264 (H.264 decoder) --------------------------------------------
if [ ! -d openh264 ]; then
  git clone --depth 1 --branch "$OPENH264_TAG" https://github.com/cisco/openh264.git
fi
cd openh264
make OS=android NDKROOT="$NDK" TARGET="$API" NDKLEVEL=29 ARCH=arm64 libraries
make OS=android NDKROOT="$NDK" TARGET="$API" NDKLEVEL=29 ARCH=arm64 PREFIX="$WORK/openh264-prefix" install
cd "$WORK"

# --- 2. pjproject ------------------------------------------------------------
if [ ! -d pjproject ]; then
  git clone --depth 1 --branch "$PJ_TAG" https://github.com/pjsip/pjproject.git
fi
cd pjproject
cat > pjlib/include/pj/config_site.h <<'EOF'
#define PJ_CONFIG_ANDROID 1
#include <pj/config_site_sample.h>
#define PJMEDIA_HAS_VIDEO 1
EOF

# UDP/TCP only (no --with-ssl); receive-only video via openh264; no oboe (OpenSL ES audio).
./configure-android --use-ndk-cflags --with-openh264="$WORK/openh264-prefix"
make dep
make clean
make

# --- 3. SWIG Java bindings (run serially: the java target races under -j) -----
cd pjsip-apps/src/swig/java
make -j1   # produces android/pjsua2/src/main/{jniLibs/$ABI/libpjsua2.so, java/org/pjsip/pjsua2/*.java}
cd "$WORK"

# --- 4. Vendor artifacts into the app ---------------------------------------
SWIG_OUT="$WORK/pjproject/pjsip-apps/src/swig/java/android/pjsua2/src/main"
mkdir -p "$APP_MAIN/jniLibs/$ABI" "$APP_MAIN/java/org/pjsip/pjsua2"
cp "$SWIG_OUT/jniLibs/$ABI/libpjsua2.so"     "$APP_MAIN/jniLibs/$ABI/"
cp "$SWIG_OUT/jniLibs/$ABI/libc++_shared.so" "$APP_MAIN/jniLibs/$ABI/"
cp "$WORK/openh264-prefix/lib/libopenh264.so" "$APP_MAIN/jniLibs/$ABI/"
rm -f "$APP_MAIN/java/org/pjsip/pjsua2/"*.java
cp "$SWIG_OUT/java/org/pjsip/pjsua2/"*.java "$APP_MAIN/java/org/pjsip/pjsua2/"
cp "$SWIG_OUT/java/org/pjsip/PjCamera"*.java "$APP_MAIN/java/org/pjsip/"

echo "PJSIP vendored into $APP_MAIN"
