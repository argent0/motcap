#!/bin/bash
# Builds the developer build, signs it with the shared key of my apps and updates it on the phone.
# It never removes the app. signing/lineage proves that the shared key replaces the debug key the app
# was first signed with; keep that file. Use: tools/install_dev.sh [--build-only]
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")/.."
BT=${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/35.0.0; KEY=${ANDROID_APP_KEY:-$HOME/.config/android-app-key}
[ -f "$KEY/key.p12" ] || { echo "The shared key is not in $KEY. Do not make a new one: restore the backup." >&2; exit 1; }
./gradlew --offline :app:assembleDevDebug
APK=app/build/outputs/apk/dev/form-check-dev.apk
"$BT/apksigner" sign --ks "$KEY/key.p12" --ks-pass "file:$KEY/password" --lineage signing/lineage --rotation-min-sdk-version 28 \
  --v1-signing-enabled false --v2-signing-enabled false --v4-signing-enabled false --out "$APK" app/build/outputs/apk/dev/debug/app-dev-debug.apk 2> >(grep -vE '^WARNING|^$' >&2)
"$BT/apksigner" verify --print-certs "$APK" 2>/dev/null | grep 'SHA-256'
[ "${1:-}" = --build-only ] && exit 0
adb install -r "$APK" || { echo "NOT INSTALLED. Do not uninstall to fix a signature problem: that deletes the clips." >&2; exit 1; }
