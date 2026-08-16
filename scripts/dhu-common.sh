#!/usr/bin/env bash
# Shared helpers for Desktop Head Unit (DHU) setup over adb.
#
# Usage: source "$(dirname "$0")/dhu-common.sh"
#
# adb may be connected over USB, TCP (wireless), or both at once. Do not call
# `adb usb` when only TCP is in use — it drops wireless sessions.
#
# Before relaunching DHU: force-stop Android Auto (gearhead), restart the head
# unit server, then connect DHU. Skipping the force-stop leaves stale projection
# state and DHU shows "Waiting for phone" or drops the adb tunnel.

DHU_DIR="${DHU_DIR:-$HOME/android/android-sdk/extras/google/auto}"
DHU_CONFIG="${DHU_CONFIG:-config/config_moving_sensors.ini}"
DHU_ADB_PORT="${DHU_ADB_PORT:-5277}"
# shellcheck source=project-tmp.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/project-tmp.sh"
DEV_TMP="${DEV_TMP:-$AA_KU_TMP}"
# auto | usb | adb — auto prefers USB when a usb: device is listed
DHU_TRANSPORT="${DHU_TRANSPORT:-auto}"
GEARHEAD_PKG="${GEARHEAD_PKG:-com.google.android.projection.gearhead}"
HEAD_UNIT_SERVICE="${GEARHEAD_PKG}/com.google.android.projection.gearhead.companion.DeveloperHeadUnitNetworkService"
ADB_RESTART_TIMEOUT="${ADB_RESTART_TIMEOUT:-8}"

adb_list_ready_serials() {
  adb devices 2>/dev/null | awk '$2 == "device" { print $1 }'
}

adb_list_emulator_serials() {
  adb_list_ready_serials | awk '/^emulator-[0-9]+$/'
}

adb_serial_is_ready() {
  local serial="$1"
  [[ -n "$serial" ]] && adb -s "$serial" get-state 2>/dev/null | grep -q '^device$'
}

resolve_adb_serial() {
  local -a emulators=()
  local -a devices=()
  local serial

  while IFS= read -r serial; do
    [[ -n "$serial" ]] && emulators+=("$serial")
  done < <(adb_list_emulator_serials)

  # Always prefer a running emulator when one is connected.
  if (( ${#emulators[@]} >= 1 )); then
    local chosen="${emulators[0]}"
    if [[ -n "${ANDROID_SERIAL:-}" ]]; then
      for serial in "${emulators[@]}"; do
        if [[ "$ANDROID_SERIAL" == "$serial" ]] && adb_serial_is_ready "$serial"; then
          export ANDROID_SERIAL
          return 0
        fi
      done
      if [[ "$ANDROID_SERIAL" != "$chosen" ]]; then
        echo "Preferring running emulator $chosen (ANDROID_SERIAL was ${ANDROID_SERIAL})." >&2
      fi
    else
      echo "Auto-selected running emulator: $chosen" >&2
    fi
    export ANDROID_SERIAL="$chosen"
    if (( ${#emulators[@]} > 1 )); then
      echo "NOTE: Multiple emulators connected; using $ANDROID_SERIAL (set ANDROID_SERIAL to override)." >&2
    fi
    return 0
  fi

  if [[ -n "${ANDROID_SERIAL:-}" ]]; then
    if adb_serial_is_ready "$ANDROID_SERIAL"; then
      return 0
    fi
    echo "WARNING: ANDROID_SERIAL=$ANDROID_SERIAL is not ready; re-resolving..." >&2
    unset ANDROID_SERIAL
  fi

  if [[ -n "${AVD_SERIAL:-}" ]]; then
    if adb_serial_is_ready "$AVD_SERIAL"; then
      export ANDROID_SERIAL="$AVD_SERIAL"
      echo "Using AVD_SERIAL: $ANDROID_SERIAL" >&2
      return 0
    fi
  fi

  while IFS= read -r serial; do
    [[ -n "$serial" ]] && devices+=("$serial")
  done < <(adb_list_ready_serials)

  if (( ${#devices[@]} == 1 )); then
    export ANDROID_SERIAL="${devices[0]}"
    echo "Auto-selected adb device: $ANDROID_SERIAL" >&2
    return 0
  fi
  if (( ${#devices[@]} == 0 )); then
    echo "ERROR: No adb device in 'device' state. Start an emulator or connect a phone." >&2
    adb devices -l >&2 || true
    return 1
  fi

  echo "ERROR: Multiple adb devices attached and no running emulator; set ANDROID_SERIAL." >&2
  adb devices -l >&2 || true
  return 1
}

ensure_adb_target() {
  if ! resolve_adb_serial; then
    return 1
  fi
  echo "adb target: $ANDROID_SERIAL"
  return 0
}

adb_cmd() {
  resolve_adb_serial || return 1
  adb -s "$ANDROID_SERIAL" "$@"
}

adb_device_ready() {
  if resolve_adb_serial 2>/dev/null; then
    adb -s "$ANDROID_SERIAL" get-state 2>/dev/null | grep -q '^device$'
  else
    adb get-state 2>/dev/null | grep -q '^device$'
  fi
}

adb_usb_device_present() {
  adb devices -l 2>/dev/null | awk -v serial="${ANDROID_SERIAL:-}" \
    '$2 == "device" && $0 ~ / usb:/ && (serial == "" || $1 == serial) { found = 1 } END { exit !found }'
}

adb_tcp_devices() {
  adb devices -l 2>/dev/null | awk -v serial="${ANDROID_SERIAL:-}" \
    '$2 == "device" && $1 ~ /:/ && (serial == "" || $1 == serial) { print $1 }'
}

adb_tcp_device_present() {
  [[ -n "$(adb_tcp_devices)" ]]
}

adb_devices_status() {
  echo "adb devices:"
  adb devices -l 2>/dev/null | sed '/^List of devices attached$/d;/^$/d;s/^/  /' || true
  if [[ -n "${ANDROID_SERIAL:-}" ]]; then
    echo "  target: $ANDROID_SERIAL"
  fi
}

wait_for_adb_device() {
  echo "Waiting for adb device..."
  local attempt=0
  while (( attempt < 45 )); do
    if adb_device_ready; then
      return 0
    fi
    sleep 1
    ((attempt++))
  done
  echo "ERROR: adb device not ready." >&2
  return 1
}

adb_shell_bounded() {
  local timeout_secs="$1"
  shift
  local label="${1:-shell}"
  shift

  (
    adb_cmd shell "$@" >/dev/null 2>&1 || true
  ) &
  local pid=$!
  local attempt=0
  while (( attempt < timeout_secs )); do
    if ! kill -0 "$pid" 2>/dev/null; then
      wait "$pid" 2>/dev/null || true
      return 0
    fi
    sleep 1
    ((attempt++))
  done
  kill "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
  echo "  $label: continuing after ${timeout_secs}s (adbd may still be restarting)." >&2
  return 0
}

restart_adbd_on_device() {
  echo "Restarting adbd on device..."
  resolve_adb_serial || return 1

  if adb_cmd shell getprop ro.kernel.qemu 2>/dev/null | grep -q '^1$'; then
    echo "  Skipping on emulator (force-stop already reloads LSPosed hooks)."
    return 0
  fi

  local restart_cmd="setprop ctl.restart adbd"
  local method="shell"
  if adb_cmd shell "su 0 true" >/dev/null 2>&1; then
    restart_cmd="su 0 setprop ctl.restart adbd"
    method="root"
  fi

  echo "  Sending adbd restart ($method, max ${ADB_RESTART_TIMEOUT}s)..."
  # ctl.restart adbd kills the shell session; adb shell can hang without a timeout.
  adb_shell_bounded "$ADB_RESTART_TIMEOUT" "adbd restart ($method)" "$restart_cmd"
  echo "  adbd restart requested ($method)."
  sleep 2
}

reconnect_tcp_devices() {
  local serial
  while IFS= read -r serial; do
    [[ -z "$serial" ]] && continue
    echo "  Reconnecting TCP device $serial..."
    adb connect "$serial" >/dev/null 2>&1 || true
  done < <(adb_tcp_devices)
}

refresh_adb_connection() {
  echo "Refreshing adb connection (preserves TCP when USB is not attached)..."
  resolve_adb_serial || true

  if adb_device_ready; then
    if restart_adbd_on_device; then
      sleep 2
      if adb_device_ready; then
        echo "  adbd refresh complete."
      fi
    fi
  fi

  if adb_usb_device_present; then
    echo "  USB device listed; not calling adb usb (avoids dropping TCP sessions)."
  elif adb_tcp_device_present; then
    echo "  TCP device(s) only; reconnecting wireless adb..."
    reconnect_tcp_devices
    sleep 2
  fi

  if ! adb_device_ready; then
    echo "Waiting for device after adb refresh..."
    wait_for_adb_device || true
  fi

  if adb_device_ready && adb_tcp_device_present; then
    adb_cmd reconnect device >/dev/null 2>&1 || true
    sleep 2
  fi

  if adb_device_ready; then
    adb_devices_status
    echo "adb connection refreshed."
    return 0
  fi

  echo "Device-first refresh failed; falling back to host adb restart..."
  adb kill-server 2>/dev/null || true
  adb start-server
  wait_for_adb_device
  reconnect_tcp_devices
  sleep 2
  wait_for_adb_device
}

reset_adb_connection() {
  refresh_adb_connection
}

setup_dhu_adb_forward() {
  echo "Forwarding adb port ${DHU_ADB_PORT}..."
  resolve_adb_serial || return 1
  adb_cmd forward --remove "tcp:${DHU_ADB_PORT}" 2>/dev/null || true
  adb_cmd forward "tcp:${DHU_ADB_PORT}" "tcp:${DHU_ADB_PORT}"
}

stop_head_unit_server() {
  echo "Stopping Android Auto head unit server..."
  adb_cmd shell am stopservice -n "$HEAD_UNIT_SERVICE" >/dev/null 2>&1 || true
}

force_stop_gearhead() {
  echo "Force-stopping Android Auto ($GEARHEAD_PKG)..."
  adb_cmd shell am force-stop "$GEARHEAD_PKG" >/dev/null 2>&1 || true
  sleep 2
}

start_head_unit_server() {
  echo "Starting Android Auto head unit server..."
  if adb_cmd shell am start-foreground-service -n "$HEAD_UNIT_SERVICE" >/dev/null 2>&1; then
    sleep 2
    return 0
  fi

  if adb_cmd shell am startservice -n "$HEAD_UNIT_SERVICE" >/dev/null 2>&1; then
    sleep 2
    return 0
  fi

  # Rooted lab AVD: shell uid cannot bind the service after force-stop.
  if adb_cmd shell su -c "am start-foreground-service -n $HEAD_UNIT_SERVICE" >/dev/null 2>&1; then
    sleep 2
    return 0
  fi

  echo "WARNING: Could not start head unit server via adb." >&2
  echo "  On the phone: Android Auto → ⋮ → Start head unit server" >&2
  return 1
}

restart_head_unit_server() {
  stop_head_unit_server
  sleep 1
  start_head_unit_server
}

head_unit_server_running() {
  adb_cmd shell dumpsys activity services DeveloperHeadUnitNetworkService 2>/dev/null \
    | grep -qi 'app=ProcessRecord' 2>/dev/null
}

dhu_transport_args() {
  resolve_adb_serial 2>/dev/null || true
  case "$DHU_TRANSPORT" in
    usb)
      echo "DHU transport: USB (-u) [forced]"
      DHU_TRANSPORT_ARGS=(-u)
      ;;
    adb)
      setup_dhu_adb_forward
      echo "DHU transport: ADB tunnel (-a 127.0.0.1:${DHU_ADB_PORT}) [forced]"
      DHU_TRANSPORT_ARGS=(-a "127.0.0.1:${DHU_ADB_PORT}")
      ;;
    auto)
      if [[ "${ANDROID_SERIAL:-}" == emulator-* ]] \
        || adb_cmd shell getprop ro.kernel.qemu 2>/dev/null | grep -q '^1$'; then
        setup_dhu_adb_forward
        echo "DHU transport: ADB tunnel (-a 127.0.0.1:${DHU_ADB_PORT}) [auto: emulator]"
        DHU_TRANSPORT_ARGS=(-a "127.0.0.1:${DHU_ADB_PORT}")
      elif adb_usb_device_present; then
        echo "DHU transport: USB (-u) [auto: usb device present]"
        DHU_TRANSPORT_ARGS=(-u)
      else
        setup_dhu_adb_forward
        echo "DHU transport: ADB tunnel (-a 127.0.0.1:${DHU_ADB_PORT}) [auto: tcp only]"
        DHU_TRANSPORT_ARGS=(-a "127.0.0.1:${DHU_ADB_PORT}")
      fi
      ;;
    *)
      echo "ERROR: unknown DHU_TRANSPORT=$DHU_TRANSPORT (use auto, usb, or adb)" >&2
      return 1
      ;;
  esac
}

dhu_terminal_command() {
  dhu_transport_args
  echo "cd \"$DHU_DIR\" && ./desktop-head-unit -c \"$DHU_CONFIG\" ${DHU_TRANSPORT_ARGS[*]}"
}

run_desktop_head_unit() {
  cd "$DHU_DIR"
  dhu_transport_args
  exec ./desktop-head-unit -c "$DHU_CONFIG" "${DHU_TRANSPORT_ARGS[@]}"
}

prepare_dhu_session() {
  if ! adb_device_ready; then
    refresh_adb_connection
  else
    adb_devices_status
  fi

  force_stop_gearhead
  restart_head_unit_server || true
  setup_dhu_adb_forward

  local attempt=0
  while (( attempt < 15 )); do
    if head_unit_server_running; then
      echo "Head unit server ready."
      return 0
    fi
    sleep 1
    ((attempt++))
  done
  echo "WARNING: Head unit server not confirmed running." >&2
  echo "  On the phone: Android Auto → ⋮ → Developer settings → Start head unit server" >&2
  return 1
}
