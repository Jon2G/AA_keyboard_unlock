#!/usr/bin/env bash
# Sideload archived Google Maps base + split APKs onto adb target.
#
# Usage:
#   ANDROID_SERIAL=emulator-5554 ./scripts/install-maps-apk.sh
#   ./scripts/install-maps-apk.sh maps-26.33.00.961351034-1068728190-base.apk
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

PKG="com.google.android.apps.maps"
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

has_adb_root() {
  adb_cmd shell su -c "id" 2>/dev/null | grep -q 'uid=0(root)'
}

uninstall_maps_for_sideload() {
  echo "Preparing existing $PKG for sideload..."
  adb_cmd shell pm uninstall -k --user 0 "$PKG" >/dev/null 2>&1 || true
}

root_uninstall_maps() {
  echo "Root-uninstalling $PKG (required for downgrade)..."
  adb_cmd shell su -c "pm uninstall $PKG" >/dev/null 2>&1 || true
  cat <<'EOF'

IMPORTANT: Full uninstall clears LSPosed scope for Maps.
  1. LSPosed Manager → AA_keyboard_unlock → enable com.google.android.apps.maps (all processes)
  2. Reboot the AVD
  3. Re-run DHU test

EOF
}

verify_maps_hooks() {
  echo "Verifying Maps LSPosed hooks..."
  adb_cmd logcat -c >/dev/null 2>&1 || true
  adb_cmd shell am force-stop "$PKG" >/dev/null 2>&1 || true
  sleep 1
  adb_cmd shell am start -n "$PKG/com.google.android.maps.MapsActivity" >/dev/null 2>&1 || true
  local attempt=0
  while (( attempt < 20 )); do
    if adb_cmd logcat -d -v time 2>/dev/null | grep -q '\[MAPS-INSTALL\]'; then
      echo "OK: Maps hooks loaded ([MAPS-INSTALL] in logcat)"
      return 0
    fi
    sleep 1
    ((attempt++))
  done
  echo "WARN: No [MAPS-INSTALL] after sideload — Maps hooks are not active." >&2
  echo "  LSPosed Manager → AA_keyboard_unlock → enable com.google.android.apps.maps (all processes)" >&2
  echo "  Reboot the AVD, then retry DHU." >&2
  return 1
}

grant_maps_permissions() {
  "$ROOT/scripts/grant-maps-permissions.sh"
}

install_maps_apks() {
  adb_cmd install-multiple -r -d "${INSTALL_SET[@]}"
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
  local version_code="${1:-}"
  python3 - "$MANIFEST" "$PKG" "$version_code" <<'PY'
import json, sys
path, pkg, vcode_filter = sys.argv[1:4]
with open(path) as f:
    data = json.load(f)
matches = [e for e in data.get("entries", []) if e.get("package") == pkg]
if vcode_filter:
    matches = [e for e in matches if str(e.get("versionCode")) == vcode_filter]
if not matches:
    sys.exit(1)
if vcode_filter:
    entry = matches[0]
else:
    entry = sorted(matches, key=lambda e: e.get("archivedAt", ""), reverse=True)[0]
print(entry["file"])
for s in entry.get("splits", []):
    print(s)
PY
}

lookup_version_code() {
  local base_name="$1"
  python3 - "$MANIFEST" "$PKG" "$base_name" <<'PY'
import json, sys
path, pkg, base = sys.argv[1:4]
with open(path) as f:
    data = json.load(f)
for e in data.get("entries", []):
    if e.get("package") == pkg and e.get("file") == base:
        print(e.get("versionCode", ""))
        break
PY
}

SPLIT_APKS=()

if [[ -z "$BASE_APK" ]]; then
  if [[ -f "$MANIFEST" ]]; then
    MANIFEST_FILES=()
    while IFS= read -r line; do
      [[ -n "$line" ]] && MANIFEST_FILES+=("$line")
    done < <(resolve_from_manifest 2>/dev/null || true)
    if [[ ${#MANIFEST_FILES[@]} -gt 0 ]]; then
      BASE_APK="$APK_DIR/${MANIFEST_FILES[0]}"
      for i in "${!MANIFEST_FILES[@]}"; do
        [[ "$i" -eq 0 ]] && continue
        SPLIT_APKS+=("$APK_DIR/${MANIFEST_FILES[$i]}")
      done
    fi
  fi
  if [[ -z "${BASE_APK:-}" ]]; then
    BASE_APK=$(ls -t "$APK_DIR"/maps-*-base.apk 2>/dev/null | head -1 || true)
  fi
fi

if [[ -z "${BASE_APK:-}" || ! -f "$BASE_APK" ]]; then
  if [[ -f "$APK_DIR/$1" ]]; then
    BASE_APK="$APK_DIR/$1"
  else
    echo "ERROR: Maps base APK not found: ${1:-<none>}" >&2
    exit 1
  fi
fi

if [[ ${#SPLIT_APKS[@]} -eq 0 ]]; then
  base_name="$(basename "$BASE_APK")"
  prefix="${base_name%-base.apk}"
  vcode=$(lookup_version_code "$base_name" 2>/dev/null || true)
  if [[ -n "$vcode" ]]; then
    MANIFEST_FILES=()
    while IFS= read -r line; do
      [[ -n "$line" ]] && MANIFEST_FILES+=("$line")
    done < <(resolve_from_manifest "$vcode" 2>/dev/null || true)
    if [[ ${#MANIFEST_FILES[@]} -gt 1 ]]; then
      SPLIT_APKS=()
      for i in "${!MANIFEST_FILES[@]}"; do
        [[ "$i" -eq 0 ]] && continue
        SPLIT_APKS+=("$APK_DIR/${MANIFEST_FILES[$i]}")
      done
    fi
  fi
  if [[ ${#SPLIT_APKS[@]} -eq 0 ]]; then
    shopt -s nullglob
    for split in "$APK_DIR/${prefix}"-split_*.apk; do
      SPLIT_APKS+=("$split")
    done
    shopt -u nullglob
  fi
fi

INSTALL_SET=("$BASE_APK" "${SPLIT_APKS[@]}")
for f in "${INSTALL_SET[@]}"; do
  if [[ ! -f "$f" ]]; then
    echo "ERROR: missing APK: $f" >&2
    echo "Run ./scripts/pull-maps-apk.sh on a device with this Maps build to archive splits." >&2
    exit 1
  fi
done

echo "Preparing $PKG on $(adb_cmd get-serialno 2>/dev/null || echo unknown)..."
uninstall_maps_for_sideload

echo "Installing ${#INSTALL_SET[@]} APK(s) via install-multiple..."
printf '  %s\n' "${INSTALL_SET[@]##*/}"
if ! install_maps_apks; then
  if has_adb_root; then
    root_uninstall_maps
    install_maps_apks
  else
    exit 1
  fi
fi

grant_maps_permissions

adb_cmd shell am force-stop "$PKG" >/dev/null 2>&1 || true

verify_maps_hooks || true

VERSION_NAME=$(adb_cmd shell dumpsys package "$PKG" 2>/dev/null | awk -F= '/versionName=/{print $2; exit}')
VERSION_CODE=$(adb_cmd shell dumpsys package "$PKG" 2>/dev/null | awk -F= '/versionCode=/{print $2; exit}' | awk '{print $1}')
echo "Installed $PKG versionName=$VERSION_NAME versionCode=$VERSION_CODE"
echo "Done."
