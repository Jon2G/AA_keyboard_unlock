#!/usr/bin/env bash
# Verify rooted test AVD / adb target is ready for AA_keyboard_unlock integration tests.
#
# Usage:
#   ./scripts/bootstrap-test-avd.sh
#   AVD_SERIAL=emulator-5554 ./scripts/bootstrap-test-avd.sh
#   ./scripts/bootstrap-test-avd.sh --print-rootavd-path
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

export PATH="${ANDROID_SDK_ROOT:-$HOME/android/android-sdk}/platform-tools:${ANDROID_SDK_ROOT:-$HOME/android/android-sdk}/cmdline-tools/latest/bin:$PATH"

AVD_NAME="${AVD_NAME:-AA_KU_Pixel10_Rooted}"
AVD_SERIAL="${AVD_SERIAL:-${ANDROID_SERIAL:-}}"
SDK="${ANDROID_SDK_ROOT:-$HOME/android/android-sdk}"
ROOTAVD_DIR="${ROOTAVD_DIR:-/Users/jon2g/dev/repos/rootAVD}"
PRINT_PATH=false

while [[ $# -gt 0 ]]; do
  case "$1" in
    --print-rootavd-path) PRINT_PATH=true; shift ;;
    -h|--help) sed -n '1,10p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

if [[ "$PRINT_PATH" == true ]]; then
  if [[ -x "$ROOTAVD_DIR/rootAVD.sh" ]]; then
    (cd "$ROOTAVD_DIR" && ./rootAVD.sh ListAllAVDs) || true
  else
    echo "Clone rootAVD first:"
    echo "  git clone https://gitlab.com/newbit/rootAVD.git $ROOTAVD_DIR"
    echo "Then run: (cd $ROOTAVD_DIR && ./rootAVD.sh ListAllAVDs)"
  fi
  exit 0
fi

adb_cmd() {
  if [[ -n "$AVD_SERIAL" ]]; then
    adb -s "$AVD_SERIAL" "$@"
  else
    adb "$@"
  fi
}

echo "== AA_keyboard_unlock test AVD bootstrap check =="
echo "Expected AVD name: $AVD_NAME"
echo "SDK root:          $SDK"
echo ""

if ! command -v adb >/dev/null 2>&1; then
  echo "FAIL: adb not found" >&2
  exit 1
fi

if [[ -n "$AVD_SERIAL" ]]; then
  export ANDROID_SERIAL="$AVD_SERIAL"
fi

if ! adb_cmd get-state 2>/dev/null | grep -q '^device$'; then
  echo "FAIL: no adb device. Launch $AVD_NAME from Android Studio Device Manager." >&2
  echo "  emulator -avd $AVD_NAME   # or cold boot from UI" >&2
  exit 1
fi

SERIAL=$(adb_cmd get-serial-no 2>/dev/null || echo unknown)
echo "adb serial: $SERIAL"

if ! adb_cmd shell su -c id 2>/dev/null | grep -q 'uid=0(root)'; then
  echo "FAIL: root not granted (Magisk/rootAVD)." >&2
  echo "  adb shell su   # grant in Magisk popup" >&2
  echo "  See .cursor/projects/AA_keyboard_unlock/docs/test-avd-lab.md" >&2
  exit 1
fi
echo "PASS: root available"

if adb_cmd shell pm path com.google.android.apps.maps >/dev/null 2>&1; then
  echo "PASS: Maps installed"
else
  echo "WARN: Maps not installed — sideload from archive with install-maps-apk.sh"
fi

if adb_cmd shell pm path com.google.android.projection.gearhead >/dev/null 2>&1; then
  echo "PASS: gearhead installed"
else
  echo "WARN: gearhead not installed — sideload gearhead-17.4-base.apk"
fi

if adb_cmd shell pm path org.lsposed.manager >/dev/null 2>&1 || \
   adb_cmd shell pm path com.android.shell >/dev/null 2>&1; then
  echo "INFO: check LSPosed Manager manually and scope gearhead + maps"
fi

echo ""
echo "Optional tools:"
echo "  rootAVD:              $ROOTAVD_DIR"
echo "  AlwaysTrustUserCerts: $AA_KU_TMP/tools/"
echo "  DHU launch:           $ROOT/scripts/launch-android-auto-dhu.command"
echo ""
echo "Bootstrap check passed."
