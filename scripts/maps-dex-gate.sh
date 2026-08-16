#!/usr/bin/env bash
# Run offline Maps dex discovery against archived APKs (requires adb device/emulator).
#
# Usage:
#   ./scripts/maps-dex-gate.sh
#   AA_KU_APK_DIR=/path/to/apk ./scripts/maps-dex-gate.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/src"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

export PATH="${ANDROID_SDK_ROOT:-$HOME/android/android-sdk}/platform-tools:$PATH"
export AA_KU_APK_DIR

if [[ ! -f "$AA_KU_APK_DIR/maps-manifest.json" ]]; then
  echo "ERROR: missing $AA_KU_APK_DIR/maps-manifest.json" >&2
  echo "Run ./scripts/pull-maps-apk.sh after archiving Maps builds." >&2
  exit 2
fi

if ! adb get-state 2>/dev/null | grep -q '^device$'; then
  echo "ERROR: adb device required for dex gate (DexClassLoader runs on device)." >&2
  echo "Start the rooted test AVD or connect a device, then retry." >&2
  exit 2
fi

echo "== Maps dex gate =="
echo "APK dir:  $AA_KU_APK_DIR"
echo "Device:   $(adb get-serial-no 2>/dev/null || echo unknown)"
echo ""

cd "$SRC"
VC="${AA_KU_VERSION_CODE:-99999}"
VN="${AA_KU_VERSION_NAME:-99.99.99}"
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PversionCode="$VC" -PversionName="$VN"
DEBUG_APK="$SRC/app/build/outputs/apk/debug/app-debug.apk"
TEST_APK="$SRC/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
adb install -r "$DEBUG_APK"
adb install -r "$TEST_APK"
adb shell am instrument -w \
  -e aaKuApkDir "$AA_KU_APK_DIR" \
  com.jon2g.aa_keyboard_unlock.test/androidx.test.runner.AndroidJUnitRunner

echo ""
echo "Dex gate passed for all archived Maps APKs."
