#!/usr/bin/env bash
# Read/write AA Keyboard Unlock module prefs via ContentProvider (adb).
#
# Usage:
#   ./scripts/set-module-prefs.sh enabled 1
#   ./scripts/set-module-prefs.sh maps_behavioral_hooks 0
#   ./scripts/set-module-prefs.sh unlock_launcher_parked_apps 1
#   ./scripts/set-module-prefs.sh unlock_video_parked_only 1
#   ./scripts/set-module-prefs.sh sensor_diagnostic 1
#   ./scripts/set-module-prefs.sh maps_behavioral_hooks   # read current value
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

export PATH="${ANDROID_SDK_ROOT:-$HOME/android/android-sdk}/platform-tools:$PATH"

AUTHORITY="content://com.jon2g.aa_keyboard_unlock.prefs"

usage() {
  sed -n '1,12p' "$0"
  exit "${1:-0}"
}

[[ "${1:-}" == "-h" || "${1:-}" == "--help" ]] && usage 0

KEY="${1:?key required: enabled | maps_behavioral_hooks | unlock_launcher_parked_apps | unlock_video_parked_only | sensor_diagnostic}"
VALUE="${2:-}"

case "$KEY" in
  enabled) URI="$AUTHORITY/enabled" ;;
  maps_behavioral_hooks) URI="$AUTHORITY/maps_behavioral_hooks" ;;
  unlock_launcher_parked_apps) URI="$AUTHORITY/unlock_launcher_parked_apps" ;;
  unlock_video_parked_only) URI="$AUTHORITY/unlock_video_parked_only" ;;
  sensor_diagnostic) URI="$AUTHORITY/sensor_diagnostic" ;;
  *) echo "Unknown key: $KEY" >&2; usage 2 ;;
esac

if ! adb get-state 2>/dev/null | grep -q '^device$'; then
  echo "ERROR: no adb device ready" >&2
  exit 2
fi

if [[ -z "$VALUE" ]]; then
  adb shell content query --uri "$URI" --projection value
  exit 0
fi

case "$VALUE" in
  0|1|true|false) ;;
  *)
    echo "VALUE must be 0, 1, true, or false" >&2
    exit 2
    ;;
esac

BOOL=0
[[ "$VALUE" == "1" || "$VALUE" == "true" ]] && BOOL=1

adb shell content update --uri "$URI" --bind value:i:"$BOOL"
echo "Set $KEY=$BOOL"
adb shell content query --uri "$URI" --projection value

# Mirror prefs for hooked processes when SELinux blocks XSharedPreferences / app data.
# ModulePrefs.readViaLabMirror reads this path.
LAB_MIRROR="/data/local/tmp/com.jon2g.aa_keyboard_unlock_prefs.xml"
if adb shell su -c "test -f /data/data/com.jon2g.aa_keyboard_unlock/shared_prefs/com.jon2g.aa_keyboard_unlock_prefs.xml" >/dev/null 2>&1; then
  adb shell su -c "cp /data/data/com.jon2g.aa_keyboard_unlock/shared_prefs/com.jon2g.aa_keyboard_unlock_prefs.xml $LAB_MIRROR && chmod 644 $LAB_MIRROR" >/dev/null 2>&1 \
    && echo "Lab prefs mirror: $LAB_MIRROR" \
    || echo "WARN: could not sync lab prefs mirror" >&2
fi
