#!/usr/bin/env bash
# Sideload archived Android Auto (gearhead) base + split APKs onto adb target.
#
# Usage:
#   ANDROID_SERIAL=emulator-5554 ./scripts/install-gearhead-apk.sh
#   ./scripts/install-gearhead-apk.sh gearhead-17.4.663004-174663004-base.apk
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

PKG="com.google.android.projection.gearhead"
APK_DIR="$AA_KU_APK_DIR"
MANIFEST="$APK_DIR/maps-manifest.json"
BASE_APK="${1:-}"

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
  echo "ERROR: no adb device" >&2
  exit 1
fi

resolve_from_manifest() {
  python3 - "$MANIFEST" "$PKG" <<'PY'
import json, sys
path, pkg = sys.argv[1:3]
with open(path) as f:
    data = json.load(f)
matches = [e for e in data.get("entries", []) if e.get("package") == pkg]
if not matches:
    sys.exit(1)
entry = sorted(matches, key=lambda e: e.get("archivedAt", ""), reverse=True)[0]
print(entry["file"])
for s in entry.get("splits", []):
    print(s)
PY
}

if [[ -z "$BASE_APK" ]]; then
  if [[ -f "$MANIFEST" ]]; then
    MANIFEST_FILES=()
    while IFS= read -r line; do
      [[ -n "$line" ]] && MANIFEST_FILES+=("$line")
    done < <(resolve_from_manifest 2>/dev/null || true)
    if [[ ${#MANIFEST_FILES[@]} -gt 0 ]]; then
      BASE_APK="$APK_DIR/${MANIFEST_FILES[0]}"
      SPLIT_APKS=()
      for i in "${!MANIFEST_FILES[@]}"; do
        [[ "$i" -eq 0 ]] && continue
        SPLIT_APKS+=("$APK_DIR/${MANIFEST_FILES[$i]}")
      done
    fi
  fi
  if [[ -z "${BASE_APK:-}" ]]; then
    BASE_APK=$(ls -t "$APK_DIR"/gearhead-*-base.apk 2>/dev/null | head -1 || true)
  fi
fi

if [[ -z "${BASE_APK:-}" || ! -f "$BASE_APK" ]]; then
  if [[ -f "$APK_DIR/$1" ]]; then
    BASE_APK="$APK_DIR/$1"
  else
    echo "ERROR: gearhead base APK not found: ${1:-<none>}" >&2
    exit 1
  fi
fi

if [[ -z "${SPLIT_APKS:-}" ]]; then
  base_name="$(basename "$BASE_APK")"
  prefix="${base_name%-base.apk}"
  SPLIT_APKS=()
  shopt -s nullglob
  for split in "$APK_DIR/${prefix}"-split_*.apk; do
    SPLIT_APKS+=("$split")
  done
  shopt -u nullglob
fi

INSTALL_SET=("$BASE_APK" "${SPLIT_APKS[@]}")
for f in "${INSTALL_SET[@]}"; do
  if [[ ! -f "$f" ]]; then
    echo "ERROR: missing APK: $f" >&2
    exit 1
  fi
done

echo "Preparing $PKG on $(adb_cmd get-serial-no 2>/dev/null || echo unknown)..."
adb_cmd shell pm uninstall -k --user 0 "$PKG" >/dev/null 2>&1 || true
adb_cmd shell pm disable-user --user 0 "$PKG" >/dev/null 2>&1 || true

echo "Installing ${#INSTALL_SET[@]} APK(s) via install-multiple..."
printf '  %s\n' "${INSTALL_SET[@]##*/}"
adb_cmd install-multiple -r -d "${INSTALL_SET[@]}"

adb_cmd shell am force-stop "$PKG" >/dev/null 2>&1 || true

VERSION_NAME=$(adb_cmd shell dumpsys package "$PKG" 2>/dev/null | awk -F= '/versionName=/{print $2; exit}')
echo "Installed $PKG versionName=$VERSION_NAME"
if [[ "$VERSION_NAME" == *stub* ]]; then
  echo "WARN: still showing stub version — install may have failed" >&2
  exit 1
fi
echo "Done."
