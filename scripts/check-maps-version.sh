#!/usr/bin/env bash
# Compare installed Maps version on adb device against maps-manifest.json.
#
# Exit codes:
#   0 — versionCode matches a manifest entry
#   1 — installed Maps is newer/unknown (not in manifest)
#   2 — adb/device/package error
#
# Usage:
#   ./scripts/check-maps-version.sh
#   ./scripts/check-maps-version.sh --json
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

PKG="com.google.android.apps.maps"
MANIFEST="$AA_KU_APK_DIR/maps-manifest.json"
JSON=false

while [[ $# -gt 0 ]]; do
  case "$1" in
    --json) JSON=true; shift ;;
    -h|--help)
      sed -n '1,12p' "$0"
      exit 0
      ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

if ! command -v adb >/dev/null 2>&1; then
  echo "ERROR: adb not found on PATH" >&2
  exit 2
fi
if ! adb get-state 2>/dev/null | grep -q '^device$'; then
  echo "ERROR: no adb device ready" >&2
  exit 2
fi

if ! adb shell pm path "$PKG" >/dev/null 2>&1; then
  echo "ERROR: $PKG not installed on device" >&2
  exit 2
fi

VERSION_NAME=$(adb shell dumpsys package "$PKG" 2>/dev/null | awk -F= '/versionName=/{print $2; exit}')
VERSION_CODE=$(adb shell dumpsys package "$PKG" 2>/dev/null | awk -F= '/versionCode=/{print $2; exit}' | awk '{print $1}')
SERIAL=$(adb get-serial-no 2>/dev/null || true)

if [[ -z "$VERSION_CODE" ]]; then
  echo "ERROR: could not read Maps versionCode from dumpsys" >&2
  exit 2
fi

status="unknown"
manifest_entry=""
if [[ -f "$MANIFEST" ]]; then
  status=$(python3 - "$MANIFEST" "$VERSION_CODE" <<'PY'
import json, sys
manifest, vcode = sys.argv[1], int(sys.argv[2])
with open(manifest) as f:
    data = json.load(f)
for e in data.get("entries", []):
    if e.get("package") != "com.google.android.apps.maps":
        continue
    if int(e.get("versionCode", -1)) == vcode:
        print("known")
        sys.exit(0)
codes = [
    int(e["versionCode"])
    for e in data.get("entries", [])
    if e.get("package") == "com.google.android.apps.maps"
]
if codes and vcode > max(codes):
    print("newer")
elif codes:
    print("unknown")
else:
    print("unknown")
PY
)
  manifest_entry=$(python3 - "$MANIFEST" "$VERSION_CODE" <<'PY'
import json, sys
manifest, vcode = sys.argv[1], int(sys.argv[2])
with open(manifest) as f:
    data = json.load(f)
for e in data.get("entries", []):
    if e.get("package") == "com.google.android.apps.maps" and int(e.get("versionCode", -1)) == vcode:
        print(json.dumps(e))
        break
PY
)
fi

if [[ "$JSON" == true ]]; then
  if [[ -n "$manifest_entry" ]]; then
    python3 - <<PY
import json
entry = json.loads('''$manifest_entry''')
print(json.dumps({
    "package": "$PKG",
    "versionName": "$VERSION_NAME",
    "versionCode": int("$VERSION_CODE"),
    "adbSerial": "$SERIAL",
    "status": "$status",
    "manifestEntry": entry,
    "manifestPath": "$MANIFEST",
}))
PY
  else
    python3 - <<PY
import json
print(json.dumps({
    "package": "$PKG",
    "versionName": "$VERSION_NAME",
    "versionCode": int("$VERSION_CODE"),
    "adbSerial": "$SERIAL",
    "status": "$status",
    "manifestEntry": None,
    "manifestPath": "$MANIFEST",
}))
PY
  fi
else
  echo "Device:     ${SERIAL:-unknown}"
  echo "Package:    $PKG"
  echo "Version:    $VERSION_NAME ($VERSION_CODE)"
  echo "Manifest:   $MANIFEST"
  echo "Status:     $status"
  if [[ -n "$manifest_entry" ]]; then
    echo "Entry:      $manifest_entry"
  fi
fi

case "$status" in
  known)
    exit 0
    ;;
  newer|unknown)
    if [[ "$JSON" == false ]]; then
      echo ""
      echo "Next steps:"
      echo "  1. ./scripts/pull-maps-apk.sh"
      echo "  2. Set keyboardStatus to untested in maps-manifest.json"
      echo "  3. ./scripts/maps-dex-gate.sh   (when dex fixtures exist)"
      echo "  4. Capture DHU tap log + ./scripts/triage_log.sh"
    fi
    exit 1
    ;;
  *)
    exit 2
    ;;
esac
