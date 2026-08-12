#!/usr/bin/env bash
# Pull a target app's base APK from the connected device into the project tmp apk/ dir and update manifest.
#
# Usage:
#   ./scripts/pull-target-apk.sh com.google.android.apps.maps
#   ./scripts/pull-target-apk.sh com.google.android.projection.gearhead gearhead
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

PKG="${1:?package name required}"
SHORT="${2:-${PKG##*.}}"
OUT_DIR="$AA_KU_APK_DIR"
MANIFEST="$OUT_DIR/maps-manifest.json"
mkdir -p "$OUT_DIR"

if ! command -v adb >/dev/null 2>&1; then
  echo "ERROR: adb not found" >&2
  exit 1
fi
if ! adb get-state 2>/dev/null | grep -q '^device$'; then
  echo "ERROR: no adb device" >&2
  exit 1
fi

REMOTE=$(adb shell pm path "$PKG" 2>/dev/null | head -1 | sed 's/^package://')
if [[ -z "$REMOTE" ]]; then
  echo "ERROR: package not installed: $PKG" >&2
  exit 1
fi

VERSION_NAME=$(adb shell dumpsys package "$PKG" 2>/dev/null | awk -F= '/versionName=/{print $2; exit}')
VERSION_CODE=$(adb shell dumpsys package "$PKG" 2>/dev/null | awk -F= '/versionCode=/{print $2; exit}' | awk '{print $1}')
SAFE_NAME="${VERSION_NAME//[^a-zA-Z0-9._-]/_}"
OUT_FILE="$OUT_DIR/${SHORT}-${SAFE_NAME}-${VERSION_CODE}-base.apk"

echo "Pulling $PKG ($VERSION_NAME / $VERSION_CODE)..."
adb pull "$REMOTE" "$OUT_FILE" >/dev/null
echo "Saved: $OUT_FILE"

python3 - "$MANIFEST" "$PKG" "$VERSION_NAME" "$VERSION_CODE" "$(basename "$OUT_FILE")" <<'PY'
import json, sys, datetime
path, pkg, vname, vcode, fname = sys.argv[1:6]
try:
    with open(path) as f:
        data = json.load(f)
except FileNotFoundError:
    data = {"entries": []}
entries = data.setdefault("entries", [])
for e in entries:
    if e.get("package") == pkg and str(e.get("versionCode")) == str(vcode):
        e["file"] = fname
        e["versionName"] = vname
        e["archivedAt"] = datetime.date.today().isoformat()
        break
else:
    entries.append({
        "package": pkg,
        "versionName": vname,
        "versionCode": int(vcode),
        "file": fname,
        "archivedAt": datetime.date.today().isoformat(),
        "keyboardStatus": "untested",
        "aaVersion": "",
        "notes": "",
    })
with open(path, "w") as f:
    json.dump(data, f, indent=2)
    f.write("\n")
print(f"Updated manifest: {path}")
PY
