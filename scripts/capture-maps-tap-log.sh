#!/usr/bin/env bash
# Capture AA Keyboard Unlock logcat during Maps search tap on DHU (moving config).
#
# Usage:
#   ./scripts/capture-maps-tap-log.sh
#   ./scripts/capture-maps-tap-log.sh --duration 30
#
# Manual: connect DHU, open Maps in AA, tap search once during capture window.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

DURATION=25
while [[ $# -gt 0 ]]; do
  case "$1" in
    --duration) DURATION="${2:?}"; shift 2 ;;
    -h|--help)
      sed -n '1,12p' "$0"
      exit 0
      ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

export PATH="${ANDROID_SDK_ROOT:-$HOME/android/android-sdk}/platform-tools:$PATH"

if ! adb get-state 2>/dev/null | grep -q '^device$'; then
  echo "ERROR: no adb device ready" >&2
  exit 2
fi

PKG="com.google.android.apps.maps"
VERSION_CODE=$(adb shell dumpsys package "$PKG" 2>/dev/null | awk -F= '/versionCode=/{print $2; exit}' | awk '{print $1}')
if [[ -z "$VERSION_CODE" ]]; then
  echo "ERROR: could not read Maps versionCode" >&2
  exit 2
fi

LOG_DIR="$AA_KU_LOG_DIR/maps-regression"
mkdir -p "$LOG_DIR"
LOG="$LOG_DIR/${VERSION_CODE}-tap.log"

echo "== Capture Maps tap log =="
echo "Maps versionCode: $VERSION_CODE"
echo "Duration:         ${DURATION}s"
echo "Output:           $LOG"
echo ""
echo "During capture: open Maps on DHU and tap search once."
echo ""

adb logcat -c
adb shell pm clear "$PKG" >/dev/null 2>&1 || true
sleep 1
"$ROOT/scripts/grant-maps-permissions.sh" || echo "WARN: could not grant Maps permissions (root required)" >&2
adb shell am force-stop "$PKG" >/dev/null 2>&1 || true

adb logcat -v time 2>&1 | rg --line-buffered 'AAKeyboardUnlock|MAPS-DRIVE|MAPS-INSTALL|GH-INSTALL|MAPS-004|MAPS-CAR|MAPS-001|MAPS-002' >"$LOG" &
PID=$!
sleep 2
adb shell am start -n "$PKG/com.google.android.maps.MapsActivity" >/dev/null 2>&1 || true
sleep "$DURATION"
kill "$PID" 2>/dev/null || true
wait "$PID" 2>/dev/null || true

echo "Captured $(wc -l <"$LOG" | tr -d ' ') lines"
echo ""
"$ROOT/scripts/triage_log.sh" "$LOG"
