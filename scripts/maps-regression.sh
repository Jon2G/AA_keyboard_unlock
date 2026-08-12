#!/usr/bin/env bash
# Install each Maps APK listed in the project tmp maps-manifest.json and capture cold-start module logs.
#
# Manual step after each install: connect AA, tap search, confirm QWERTY; then update keyboardStatus in manifest.
#
# Usage:
#   ./scripts/maps-regression.sh
#   ./scripts/maps-regression.sh --install-only maps-26.31-base.apk
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

APK_DIR="$AA_KU_APK_DIR"
LOG_DIR="$AA_KU_LOG_DIR/maps-regression"
MANIFEST="$APK_DIR/maps-manifest.json"
INSTALL_ONLY=false
SINGLE=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --install-only) INSTALL_ONLY=true; shift ;;
    -*) echo "Unknown option: $1" >&2; exit 1 ;;
    *) SINGLE="$1"; shift ;;
  esac
done

mkdir -p "$LOG_DIR"

run_capture() {
  local label="$1"
  local log="$LOG_DIR/${label}-cold.log"
  adb logcat -c
  adb shell am force-stop com.google.android.apps.maps
  sleep 1
  timeout 25 adb logcat -s AAKeyboardUnlock:* >"$log" 2>&1 &
  local pid=$!
  adb shell am start -n com.google.android.apps.maps/com.google.android.maps.MapsActivity >/dev/null 2>&1 || true
  sleep 20
  kill "$pid" 2>/dev/null || true
  echo "  log: $log"
  "$ROOT/scripts/triage_log.sh" "$log" | tail -20 || true
}

if [[ -n "$SINGLE" ]]; then
  "$ROOT/scripts/install-maps-apk.sh" "$SINGLE"
  if [[ "$INSTALL_ONLY" == true ]]; then exit 0; fi
  vc=$(adb shell dumpsys package com.google.android.apps.maps | awk -F= '/versionCode=/{print $2; exit}' | awk '{print $1}')
  run_capture "${vc}"
  exit 0
fi

if [[ ! -f "$MANIFEST" ]]; then
  echo "No manifest at $MANIFEST — run pull-maps-apk.sh first" >&2
  exit 1
fi

python3 - "$MANIFEST" "$APK_DIR" <<'PY' | while IFS= read -r file; do
import json, sys, os
manifest, apk_dir = sys.argv[1:3]
with open(manifest) as f:
    data = json.load(f)
for e in data.get("entries", []):
    if e.get("package") != "com.google.android.apps.maps":
        continue
    path = os.path.join(apk_dir, e["file"])
    if os.path.isfile(path):
        print(path)
PY
  echo ""
  echo "== Installing $(basename "$file") =="
  adb install -r -d "$file"
  adb shell am force-stop com.google.android.apps.maps
  vc=$(basename "$file" | rg -o '[0-9]{9,}' | tail -1 || echo "unknown")
  if [[ "$INSTALL_ONLY" == false ]]; then
    run_capture "$vc"
  fi
  echo "  -> Tap search on AA and set keyboardStatus in $MANIFEST"
done

echo ""
echo "Regression capture complete. Logs: $LOG_DIR"
