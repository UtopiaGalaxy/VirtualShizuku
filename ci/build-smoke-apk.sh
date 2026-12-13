#!/usr/bin/env bash
# Build the smoke APK without Gradle: javac + d8 + aapt2 + zipalign + apksigner.
# Requires ANDROID_HOME (or ANDROID_SDK_ROOT) with platforms;android-34 and
# build-tools;34.0.0, plus JDK 17.
set -euo pipefail
cd "$(dirname "$0")/.."

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
BT="$SDK/build-tools/34.0.0"
OUT="smoke/build"
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

javac -cp "$ANDROID_JAR" -d "$OUT/classes" \
  $(find injectadb-api/src/main/java virtualshizuku/src/main/java \
         virtualshizuku-android/src/main/java smoke/src/main/java -name '*.java')

"$BT/d8" --lib "$ANDROID_JAR" --min-api 23 --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

"$BT/aapt2" link -I "$ANDROID_JAR" \
  --manifest smoke/src/main/AndroidManifest.xml \
  -o "$OUT/smoke-unsigned.apk"

(cd "$OUT/dex" && zip -q "../smoke-unsigned.apk" classes.dex)

"$BT/zipalign" -f 4 "$OUT/smoke-unsigned.apk" "$OUT/smoke-aligned.apk"

if [ ! -f "$OUT/debug.keystore" ]; then
  keytool -genkeypair -keystore "$OUT/debug.keystore" -storepass android \
    -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 \
    -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi

"$BT/apksigner" sign --ks "$OUT/debug.keystore" --ks-pass pass:android \
  --out "$OUT/smoke.apk" "$OUT/smoke-aligned.apk"

echo "Built $OUT/smoke.apk"
