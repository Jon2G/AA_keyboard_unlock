#!/usr/bin/env bash
# Grant Maps runtime permissions on a rooted adb target (AVD lab).
#
# Usage:
#   ANDROID_SERIAL=emulator-5554 ./scripts/grant-maps-permissions.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

PKG="${MAPS_PKG:-com.google.android.apps.maps}"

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
if ! adb_cmd shell su -c "id" 2>/dev/null | grep -q 'uid=0(root)'; then
  echo "ERROR: root unavailable (Magisk su required)" >&2
  exit 1
fi

denied_perms=()
while IFS= read -r perm; do
  perm="${perm//$'\r'/}"
  [[ -n "$perm" ]] && denied_perms+=("$perm")
done < <(
  adb_cmd shell dumpsys package "$PKG" 2>/dev/null \
    | sed -n '/runtime permissions:/,$p' \
    | grep 'granted=false' \
    | sed -n 's/.*\(android\.[^:]*\): granted=false.*/\1/p'
)

if [[ ${#denied_perms[@]} -eq 0 ]]; then
  echo "All Maps runtime permissions already granted"
  exit 0
fi

echo "Granting ${#denied_perms[@]} Maps runtime permission(s) via root..."
granted=0
for perm in "${denied_perms[@]}"; do
  if adb_cmd shell su -c "pm grant $PKG $perm" >/dev/null 2>&1; then
    granted=$((granted + 1))
  fi
done

remaining=0
while IFS= read -r n; do
  remaining="${n//$'\r'/}"
done < <(
  adb_cmd shell dumpsys package "$PKG" 2>/dev/null \
    | sed -n '/runtime permissions:/,$p' \
    | grep -c 'granted=false' || true
)

if [[ "$remaining" -eq 0 ]]; then
  echo "Granted $granted permission(s); all runtime permissions granted"
else
  echo "Granted $granted permission(s); WARN: $remaining still denied" >&2
  exit 1
fi
