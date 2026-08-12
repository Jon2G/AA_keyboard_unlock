#!/usr/bin/env bash
# Shared helpers for Desktop Head Unit (DHU) setup over adb.
#
# Usage: source "$(dirname "$0")/dhu-common.sh"
#
# adb may be connected over USB, TCP (wireless), or both at once. Do not call
# `adb usb` when only TCP is in use — it drops wireless sessions.
# Force-stopping gearhead stops the head unit server; restart it before launching DHU.

DHU_DIR="${DHU_DIR:-$HOME/android/android-sdk/extras/google/auto}"
DHU_CONFIG="${DHU_CONFIG:-config/config_moving_sensors.ini}"
DHU_ADB_PORT="${DHU_ADB_PORT:-5277}"
# shellcheck source=project-tmp.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/project-tmp.sh"
DEV_TMP="${DEV_TMP:-$AA_KU_TMP}"
# auto | usb | adb — auto prefers USB when a usb: device is listed
DHU_TRANSPORT="${DHU_TRANSPORT:-auto}"
HEAD_UNIT_SERVICE="com.google.android.projection.gearhead/com.google.android.projection.gearhead.companion.DeveloperHeadUnitNetworkService"

adb_device_ready() {
  adb get-state 2>/dev/null | grep -q '^device$'
}

adb_usb_device_present() {
  adb devices -l 2>/dev/null | awk '$2 == "device" && $0 ~ / usb:/ { found = 1 } END { exit !found }'
}

adb_tcp_devices() {
  adb devices -l 2>/dev/null | awk '$2 == "device" && $1 ~ /:/ { print $1 }'
}

adb_tcp_device_present() {
  [[ -n "$(adb_tcp_devices)" ]]
}

adb_devices_status() {
  echo "adb devices:"
  adb devices -l 2>/dev/null | sed '/^List of devices attached$/d;/^$/d;s/^/  /' || true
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

restart_adbd_on_device() {
  echo "Restarting adbd on device..."
  adb shell setprop ctl.restart adbd >/dev/null 2>&1 || true
  if adb shell "su 0 setprop ctl.restart adbd" >/dev/null 2>&1; then
    echo "  adbd restart requested (root)."
  elif adb shell setprop ctl.restart adbd >/dev/null 2>&1; then
    echo "  adbd restart requested (shell)."
  else
    echo "  adbd restart via setprop not permitted."
  fi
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

  if adb_device_ready; then
    restart_adbd_on_device
    sleep 2
    if adb_device_ready; then
      echo "  adbd restart complete."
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
    adb reconnect device >/dev/null 2>&1 || true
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
  adb forward --remove "tcp:${DHU_ADB_PORT}" 2>/dev/null || true
  adb forward "tcp:${DHU_ADB_PORT}" "tcp:${DHU_ADB_PORT}"
}

stop_head_unit_server() {
  echo "Stopping Android Auto head unit server..."
  adb shell am stopservice -n "$HEAD_UNIT_SERVICE" >/dev/null 2>&1 || true
}

restart_head_unit_server() {
  stop_head_unit_server
  sleep 1
  echo "Starting Android Auto head unit server..."
  if adb shell am start-foreground-service -n "$HEAD_UNIT_SERVICE" >/dev/null 2>&1; then
    sleep 2
    return 0
  fi

  if adb shell am startservice -n "$HEAD_UNIT_SERVICE" >/dev/null 2>&1; then
    sleep 2
    return 0
  fi

  echo "WARNING: Could not start head unit server via adb." >&2
  echo "  On the phone: Android Auto → ⋮ → Start head unit server" >&2
  return 1
}

head_unit_server_running() {
  adb shell dumpsys activity services DeveloperHeadUnitNetworkService 2>/dev/null \
    | grep -qi 'app=ProcessRecord' 2>/dev/null
}

dhu_transport_args() {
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
      if adb_usb_device_present; then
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
  setup_dhu_adb_forward
  restart_head_unit_server || true
}
