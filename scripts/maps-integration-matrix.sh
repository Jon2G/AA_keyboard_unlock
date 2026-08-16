#!/usr/bin/env bash
# Integration matrix: sideload each archived Maps APK on test AVD, capture cold logs, triage.
#
# Requires: rooted adb device/emulator (see bootstrap-test-avd.sh), logging/debug module installed.
# Manual: after each install, connect DHU, tap Maps search once during capture (or use --cold-only).
#
# Usage:
#   AVD_SERIAL=emulator-5554 ./scripts/maps-integration-matrix.sh
#   ./scripts/maps-integration-matrix.sh --cold-only
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

export PATH="${ANDROID_SDK_ROOT:-$HOME/android/android-sdk}/platform-tools:$PATH"

APK_DIR="$AA_KU_APK_DIR"
LOG_DIR="$AA_KU_LOG_DIR/maps-regression"
MANIFEST="$APK_DIR/maps-manifest.json"
COLD_ONLY=false
AVD_SERIAL="${AVD_SERIAL:-${ANDROID_SERIAL:-}}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --cold-only) COLD_ONLY=true; shift ;;
    -h|--help) sed -n '1,14p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

adb_cmd() {
  if [[ -n "$AVD_SERIAL" ]]; then
    adb -s "$AVD_SERIAL" "$@"
  else
    adb "$@"
  fi
}

if [[ -n "$AVD_SERIAL" ]]; then
  export ANDROID_SERIAL="$AVD_SERIAL"
fi

"$ROOT/scripts/bootstrap-test-avd.sh" || exit 1

if [[ ! -f "$MANIFEST" ]]; then
  echo "ERROR: missing $MANIFEST" >&2
  exit 2
fi

mkdir -p "$LOG_DIR"
FAILURES=0

run_capture() {
  local label="$1"
  local log="$LOG_DIR/${label}-integration.log"
  adb_cmd logcat -c
  adb_cmd shell am force-stop com.google.android.apps.maps
  sleep 1
  timeout 30 adb_cmd logcat -s AAKeyboardUnlock:* >"$log" 2>&1 &
  local pid=$!
  adb_cmd shell am start -n com.google.android.apps.maps/com.google.android.maps.MapsActivity >/dev/null 2>&1 || true
  if [[ "$COLD_ONLY" == false ]]; then
    echo "  Tap Maps search on DHU now (${label})..."
    sleep 25
  else
    sleep 20
  fi
  kill "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
  echo "  log: $log"
  if ! "$ROOT/scripts/triage_log.sh" "$log"; then
    FAILURES=$((FAILURES + 1))
  fi
}

echo "== Maps integration matrix =="
echo "Manifest: $MANIFEST"
echo "Logs:     $LOG_DIR"
echo ""

while IFS=$'\t' read -r file versionCode versionName; do
  [[ -z "$file" ]] && continue
  echo ""
  echo "== $versionName ($versionCode) =="
  "$ROOT/scripts/install-maps-apk.sh" "$file"
  adb_cmd shell pm clear com.google.android.apps.maps >/dev/null 2>&1 || true
  run_capture "$versionCode"
  echo "  -> Update keyboardStatus in $MANIFEST after manual QWERTY confirmation"
done < <(python3 - "$MANIFEST" <<'PY'
import json, sys
with open(sys.argv[1]) as f:
    data = json.load(f)
for e in data.get("entries", []):
    if e.get("package") != "com.google.android.apps.maps":
        continue
    print("\t".join([e["file"], str(e["versionCode"]), e.get("versionName", "")]))
PY
)

echo ""
if [[ "$FAILURES" -gt 0 ]]; then
  echo "Integration matrix finished with $FAILURES triage failure(s)." >&2
  exit 1
fi
echo "Integration matrix triage passed for all archived builds."
