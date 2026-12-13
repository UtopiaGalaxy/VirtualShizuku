#!/usr/bin/env bash
# Compile the Android module against android.jar.
# Set ANDROID_JAR, or have the SDK platform at the default location.
set -euo pipefail
cd "$(dirname "$0")"
ANDROID_JAR="${ANDROID_JAR:-/opt/android-sdk/platforms/android-34/android.jar}"
OUT="$(mktemp -d)"
javac -cp "$ANDROID_JAR" -d "$OUT" \
  $(find injectadb-api/src/main/java virtualshizuku/src/main/java virtualshizuku-android/src/main/java -name '*.java')
echo "Android module compiles OK"
