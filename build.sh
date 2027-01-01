#!/bin/sh
set -eu

ROOT="$(cd "$(dirname "$0")" && pwd)"
AJAR="$ROOT/libs/android.jar"
if [ ! -f "$AJAR" ]; then
  if [ -n "${ANDROID_HOME:-}" ] && [ -f "$ANDROID_HOME/platforms/android-33/android.jar" ]; then
    AJAR="$ANDROID_HOME/platforms/android-33/android.jar"
  elif [ -n "${ANDROID_SDK_ROOT:-}" ] && [ -f "$ANDROID_SDK_ROOT/platforms/android-33/android.jar" ]; then
    AJAR="$ANDROID_SDK_ROOT/platforms/android-33/android.jar"
  else
    echo "android.jar not found. Put Android SDK API 33 android.jar in libs/android.jar or set ANDROID_HOME." >&2
    exit 1
  fi
fi
BUILD="$ROOT/build"

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

aapt2 compile --dir "$ROOT/res" -o "$BUILD/res.zip"
aapt2 link \
  --manifest "$ROOT/AndroidManifest.xml" \
  -I "$AJAR" \
  --java "$BUILD/gen" \
  --min-sdk-version 24 \
  --target-sdk-version 33 \
  -o "$BUILD/base.apk" \
  "$BUILD/res.zip"

find "$ROOT/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
javac -source 8 -target 8 -encoding UTF-8 \
  -bootclasspath "$AJAR" \
  -classpath "$AJAR" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"

find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
d8 --lib "$AJAR" --min-api 24 --output "$BUILD/dex" @"$BUILD/classes.txt"

(cd "$BUILD/dex" && zip -q -X "$BUILD/base.apk" classes.dex)

mkdir -p "$ROOT/keystore"
if [ ! -f "$ROOT/keystore/mylocal.jks" ]; then
  keytool -genkeypair \
    -keystore "$ROOT/keystore/mylocal.jks" -storepass mylocal123 -keypass mylocal123 \
    -alias mylocal -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=MyLocal" -noprompt >/dev/null 2>&1
fi

apksigner sign \
  --ks "$ROOT/keystore/mylocal.jks" --ks-pass pass:mylocal123 --key-pass pass:mylocal123 \
  --out "$ROOT/MyLocal.apk" "$BUILD/base.apk"

apksigner verify --print-certs "$ROOT/MyLocal.apk" | head -3
aapt2 dump badging "$ROOT/MyLocal.apk" | head -3
ls -lh "$ROOT/MyLocal.apk"
