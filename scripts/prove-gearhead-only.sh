#!/usr/bin/env bash
# Capture a gearhead-only proof log: Maps behavioral hooks OFF, downstream probes ON.
#
# Prerequisites: rooted device, LSPosed, module scoped to gearhead + maps, DHU running.
#
# Usage:
#   AVD_SERIAL=emulator-5554 ./scripts/prove-gearhead-only.sh
#   ./scripts/prove-gearhead-only.sh --duration 90 --warm-cache
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

DURATION=75
WARM_CACHE=0
RESTORE_HOOKS=1
while [[ $# -gt 0 ]]; do
  case "$1" in
    --duration) DURATION="${2:?}"; shift 2 ;;
    --warm-cache) WARM_CACHE=1; shift ;;
    --no-restore) RESTORE_HOOKS=0; shift ;;
    -h|--help)
      sed -n '1,20p' "$0"
      exit 0
      ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

export PATH="${ANDROID_SDK_ROOT:-$HOME/android/android-sdk}/platform-tools:$PATH"

GEARHEAD_PKG="com.google.android.projection.gearhead"
MAPS_PKG="com.google.android.apps.maps"

if ! adb get-state 2>/dev/null | grep -q '^device$'; then
  echo "ERROR: no adb device ready" >&2
  exit 2
fi

VERSION_CODE=$(adb shell dumpsys package "$MAPS_PKG" 2>/dev/null | awk -F= '/versionCode=/{print $2; exit}' | awk '{print $1}')
if [[ -z "$VERSION_CODE" ]]; then
  echo "ERROR: Maps not installed" >&2
  exit 2
fi

LOG_DIR="$AA_KU_LOG_DIR/gearhead-only-proof"
mkdir -p "$LOG_DIR"
STAMP=$(date +%Y%m%d-%H%M%S)
LOG="$LOG_DIR/${VERSION_CODE}-${STAMP}.log"

echo "== Gearhead-only proof capture =="
echo "Maps versionCode: $VERSION_CODE"
echo "Log:              $LOG"
echo ""

if [[ "$WARM_CACHE" -eq 1 ]]; then
  echo "[1/6] Warm Maps discovery cache (behavioral ON briefly)..."
  "$ROOT/scripts/set-module-prefs.sh" maps_behavioral_hooks 1 >/dev/null
  adb shell am force-stop "$MAPS_PKG" >/dev/null 2>&1 || true
  adb shell am start -n "$MAPS_PKG/com.google.android.maps.MapsActivity" >/dev/null 2>&1 || true
  sleep 8
  adb shell am force-stop "$MAPS_PKG" >/dev/null 2>&1 || true
else
  echo "[1/6] Skipping cache warm (pass --warm-cache if probe reports no targets)"
fi

echo "[2/6] Enable module + disable Maps behavioral hooks..."
"$ROOT/scripts/set-module-prefs.sh" enabled 1 >/dev/null
"$ROOT/scripts/set-module-prefs.sh" maps_behavioral_hooks 0 >/dev/null

echo "[3/6] Restart Gearhead + Maps..."
adb shell am force-stop "$GEARHEAD_PKG" >/dev/null 2>&1 || true
adb shell am force-stop "$MAPS_PKG" >/dev/null 2>&1 || true
sleep 1
"$ROOT/scripts/grant-maps-permissions.sh" >/dev/null 2>&1 || echo "WARN: grant-maps-permissions failed" >&2

if [[ -x "$ROOT/scripts/post-debug-install.sh" ]]; then
  echo "[4/6] Relaunch DHU session..."
  "$ROOT/scripts/post-debug-install.sh" >/dev/null 2>&1 || true
else
  echo "[4/6] post-debug-install.sh not found — start DHU manually"
fi

echo "[5/6] Capturing ${DURATION}s — during window:"
echo "  • Focus the Desktop Head Unit window"
echo "  • Open Maps on DHU"
echo "  • Press Ctrl+U on DHU (keyboard unlock probe — QWERTY must open here)"
echo "  • Tap search once on DHU Maps if keyboard did not open from Ctrl+U alone"
echo "  • Optional: Shift+U in DHU (type-11 restriction toggle; not the QWERTY probe)"
echo "  • Optional: open GameSnacks to confirm global unlock"
echo ""

adb logcat -c
adb logcat -v time 2>&1 | rg --line-buffered \
  'AAKeyboardUnlock|MAPS-PROOF|MAPS-INSTALL|MAPS-DRIVE|GH-INSTALL|GH-DRIVE|GH-KBD|GH-MAPS|HOOK.*loc\.|Spoofing driving|parkedOnly' \
  >"$LOG" &
PID=$!
sleep 2
adb shell am start -n "$MAPS_PKG/com.google.android.maps.MapsActivity" >/dev/null 2>&1 || true
sleep "$DURATION"
kill "$PID" 2>/dev/null || true
wait "$PID" 2>/dev/null || true

echo "[6/6] Triage..."
echo ""
"$ROOT/scripts/triage-gearhead-only-proof.sh" "$LOG"

if [[ "$RESTORE_HOOKS" -eq 1 ]]; then
  echo ""
  echo "Restoring Maps behavioral hooks (required for Maps keyboard)..."
  "$ROOT/scripts/set-module-prefs.sh" maps_behavioral_hooks 1 >/dev/null
  adb shell am force-stop "$MAPS_PKG" >/dev/null 2>&1 || true
  echo "Maps behavioral hooks ON — force-stop Maps and reopen on DHU before testing keyboard."
fi
