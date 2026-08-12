#!/usr/bin/env bash
# Sideload a Maps APK from the project tmp apk/ archive (supports downgrade with -d).
#
# Usage:
#   ./scripts/install-maps-apk.sh maps-26.31-base.apk
#   ./scripts/install-maps-apk.sh   # newest maps-*-base.apk in archive
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

APK_DIR="$AA_KU_APK_DIR"
APK="${1:-}"

if [[ -z "$APK" ]]; then
  APK=$(ls -t "$APK_DIR"/maps-*-base.apk 2>/dev/null | head -1 || true)
fi
if [[ -z "$APK" || ! -f "$APK" ]]; then
  if [[ -f "$APK_DIR/$1" ]]; then
    APK="$APK_DIR/$1"
  else
    echo "ERROR: APK not found: ${1:-<none>}" >&2
    exit 1
  fi
fi

echo "Installing $APK ..."
adb install -r -d "$APK"
adb shell am force-stop com.google.android.apps.maps
echo "Done. Maps force-stopped."
