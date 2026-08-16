#!/usr/bin/env bash
# Archive Google Maps base + split APKs from the connected device.
#
# Usage:
#   ANDROID_SERIAL=emulator-5554 ./scripts/pull-maps-apk.sh
#   ./scripts/pull-maps-apk.sh 192.168.68.105:5555
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

PKG="com.google.android.apps.maps"
SHORT="maps"
OUT_DIR="$AA_KU_APK_DIR"
MANIFEST="$OUT_DIR/maps-manifest.json"
mkdir -p "$OUT_DIR"

if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
  sed -n '1,8p' "$0"
  exit 0
fi

if [[ -n "${1:-}" && "$1" != -* ]]; then
  export ANDROID_SERIAL="$1"
fi

export PATH="${ANDROID_SDK_ROOT:-$HOME/android/android-sdk}/platform-tools:$PATH"

adb_cmd() {
  if [[ -n "${ANDROID_SERIAL:-}" ]]; then
    adb -s "$ANDROID_SERIAL" "$@"
  else
    adb "$@"
  fi
}

if ! command -v adb >/dev/null 2>&1; then
  echo "ERROR: adb not found" >&2
  exit 1
fi
if ! adb_cmd get-state 2>/dev/null | grep -q '^device$'; then
  echo "ERROR: no adb device (set ANDROID_SERIAL to the source phone/emulator)" >&2
  exit 1
fi

SERIAL=$(adb_cmd get-serialno 2>/dev/null || echo unknown)
echo "Source device: $SERIAL"

REMOTE_PATHS=()
while IFS= read -r line; do
  [[ -n "$line" ]] && REMOTE_PATHS+=("$line")
done < <(adb_cmd shell pm path "$PKG" 2>/dev/null | sed 's/^package://' | tr -d '\r')
if [[ ${#REMOTE_PATHS[@]} -eq 0 ]]; then
  echo "ERROR: package not installed: $PKG" >&2
  exit 1
fi

VERSION_NAME=$(adb_cmd shell dumpsys package "$PKG" 2>/dev/null | awk -F= '/versionName=/{print $2; exit}')
VERSION_CODE=$(adb_cmd shell dumpsys package "$PKG" 2>/dev/null | awk -F= '/versionCode=/{print $2; exit}' | awk '{print $1}')
SAFE_NAME="${VERSION_NAME//[^a-zA-Z0-9._-]/_}"
PREFIX="${SHORT}-${SAFE_NAME}-${VERSION_CODE}"

echo "Pulling $PKG ($VERSION_NAME / $VERSION_CODE) — ${#REMOTE_PATHS[@]} APK(s)..."

BASE_FILE=""
SPLIT_FILES=()
for remote in "${REMOTE_PATHS[@]}"; do
  leaf="${remote##*/}"
  if [[ "$leaf" == "base.apk" ]]; then
    suffix="base"
  elif [[ "$leaf" == split_*.apk ]]; then
    suffix="${leaf%.apk}"
  else
    suffix="${leaf%.apk}"
  fi
  out_file="$OUT_DIR/${PREFIX}-${suffix}.apk"
  echo "  pull $leaf -> $(basename "$out_file")"
  adb_cmd pull "$remote" "$out_file" >/dev/null
  if [[ "$suffix" == "base" ]]; then
    BASE_FILE="$(basename "$out_file")"
  else
    SPLIT_FILES+=("$(basename "$out_file")")
  fi
done

if [[ -z "$BASE_FILE" ]]; then
  echo "ERROR: no base.apk in pm path output" >&2
  exit 1
fi

echo "Saved base: $OUT_DIR/$BASE_FILE"
if [[ ${#SPLIT_FILES[@]} -gt 0 ]]; then
  printf 'Saved splits:\n'
  printf '  %s\n' "${SPLIT_FILES[@]}"
fi

python3 - "$MANIFEST" "$PKG" "$VERSION_NAME" "$VERSION_CODE" "$BASE_FILE" "${SPLIT_FILES[@]}" <<'PY'
import json, sys, datetime
path, pkg, vname, vcode, base = sys.argv[1:6]
splits = sys.argv[6:]
try:
    with open(path) as f:
        data = json.load(f)
except FileNotFoundError:
    data = {"entries": []}
entries = data.setdefault("entries", [])
entry = None
for e in entries:
    if e.get("package") == pkg and str(e.get("versionCode")) == str(vcode):
        entry = e
        break
if entry is None:
    entry = {
        "package": pkg,
        "versionName": vname,
        "versionCode": int(vcode),
        "file": base,
        "archivedAt": datetime.date.today().isoformat(),
        "keyboardStatus": "untested",
        "aaVersion": "17.4",
        "notes": f"pulled from device; {len(splits)} split(s)",
    }
    entries.append(entry)
else:
    entry["file"] = base
    entry["versionName"] = vname
    entry["archivedAt"] = datetime.date.today().isoformat()
    if splits:
        entry["notes"] = (entry.get("notes") or "").split("; splits")[0].rstrip()
        entry["notes"] = f"{entry['notes']}; {len(splits)} split(s) archived {datetime.date.today().isoformat()}".strip("; ")
entry["splits"] = splits
with open(path, "w") as f:
    json.dump(data, f, indent=2)
    f.write("\n")
print(f"Updated manifest: {path}")
PY
