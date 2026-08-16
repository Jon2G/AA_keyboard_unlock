#!/usr/bin/env bash
# After installing the debug module, reset target apps, adb, and DHU.
#
# DHU is started here and should stay running for the whole debug session.
# Do not stop or restart it until the next debug reinstall (when this script runs again).
# Only post-debug-install.sh should kill desktop-head-unit.
#
# Usage: ./scripts/post-debug-install.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=scripts/dhu-common.sh
source "$ROOT/scripts/dhu-common.sh"

DHU_LOG="${DHU_LOG:-/tmp/aa-keyboard-unlock-dhu.log}"

stop_debug_tools() {
  if pgrep -f desktop-head-unit >/dev/null 2>&1; then
    echo "Stopping existing desktop-head-unit..."
    pkill -f desktop-head-unit || true
    sleep 1
  fi
}

wait_for_process() {
  local pattern="$1"
  local timeout="${2:-20}"
  local attempt=0
  while (( attempt < timeout )); do
    if pgrep -f "$pattern" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
    ((attempt++))
  done
  return 1
}

launch_in_terminal() {
  local cmd="$1"
  if [[ "$(uname -s)" != "Darwin" ]]; then
    echo "ERROR: launch_in_terminal requires macOS Terminal (Darwin)." >&2
    return 1
  fi

  local escaped="${cmd//\\/\\\\}"
  escaped="${escaped//\"/\\\"}"
  osascript -e "tell application \"Terminal\" to do script \"$escaped\""
}

launch_dhu() {
  local output dhu_cmd transport_line
  output="$(dhu_terminal_command)"
  transport_line="$(printf '%s\n' "$output" | awk '/^DHU transport:/ { line = $0 } END { print line }')"
  dhu_cmd="$(printf '%s\n' "$output" | tail -1)"
  echo "Starting desktop-head-unit in Terminal (${transport_line:-see log})..."
  launch_in_terminal "${dhu_cmd} 2>&1 | tee -a \"$DHU_LOG\""
}

verify_dhu() {
  if wait_for_process desktop-head-unit 25; then
    echo "desktop-head-unit is running."
    return 0
  fi
  echo "ERROR: desktop-head-unit did not stay running." >&2
  return 1
}

if ! command -v adb >/dev/null 2>&1; then
  echo "ERROR: adb not found." >&2
  exit 1
fi

if ! ensure_adb_target; then
  echo "ERROR: No adb device ready. Start the test AVD or connect a device." >&2
  exit 1
fi

if [[ ! -x "$DHU_DIR/desktop-head-unit" ]]; then
  echo "ERROR: desktop-head-unit not found at $DHU_DIR/desktop-head-unit" >&2
  exit 1
fi

if [[ ! -f "$DHU_DIR/$DHU_CONFIG" ]]; then
  echo "ERROR: DHU config not found at $DHU_DIR/$DHU_CONFIG" >&2
  exit 1
fi

stop_debug_tools

echo "Force-stopping Android Auto and Maps..."
adb_cmd shell am force-stop com.google.android.projection.gearhead
adb_cmd shell am force-stop com.google.android.apps.maps

refresh_adb_connection

echo "Preparing DHU session (head unit server + adb forward)..."
if ! prepare_dhu_session; then
  echo "WARNING: Head unit server not confirmed — DHU may disconnect immediately." >&2
  echo "  On the emulator: Android Auto → ⋮ → Developer settings → Start head unit server" >&2
fi

launch_dhu
sleep 3

if verify_dhu; then
  echo "Post-debug install steps complete."
else
  echo "Post-debug install finished with errors. Check $DHU_LOG." >&2
  exit 1
fi
