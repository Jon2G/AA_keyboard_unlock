#!/usr/bin/env bash
# Phase 1 / Phase 2 DHU driving-signal state matrix helper.
#
# Verifies [sensors] config and emits reproducible DHU command scripts covering:
#   S0 parked, S1 bitmask-only, S2 driving composite (physical + reverse order),
#   S3 stopped in Drive, S4 recovery (immediately after S2), 4 single-variable
#   ablations from S2, cold-start S2 (H3 latch check), and optional moving location.
#
# Usage:
#   ./scripts/dhu-driving-matrix.sh --verify-config
#   ./scripts/dhu-driving-matrix.sh --emit-commands [all|S0|S1|S2|S2-rev|S3|S4|ablations|cold-start|gps]
#   ./scripts/dhu-driving-matrix.sh --write-script <out.txt> [state]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=scripts/dhu-common.sh
source "$ROOT/scripts/dhu-common.sh"

usage() {
  sed -n '1,13p' "$0"
  exit "${1:-0}"
}

verify_sensors_ini() {
  local ini_path="$1"
  local missing=0
  if [[ ! -f "$ini_path" ]]; then
    echo "FAIL: DHU config missing: $ini_path" >&2
    return 1
  fi
  for key in driving_status gear parking_brake speed location; do
    if ! grep -Eq "^[[:space:]]*${key}[[:space:]]*=[[:space:]]*true([[:space:]]|$)" "$ini_path"; then
      echo "FAIL: $ini_path missing '${key} = true'" >&2
      missing=$((missing + 1))
    fi
  done
  if [[ "$missing" -gt 0 ]]; then
    return 1
  fi
  echo "PASS: [sensors] verified in $ini_path (driving_status, gear, parking_brake, speed, location = true)"
}

emit_state() {
  local state="${1:-all}"
  case "$state" in
    S0)
      cat <<'EOF'
# S0 - Fully parked (baseline)
restrict none
gear 101
parking_brake true
speed 0
sleep 2
EOF
      ;;
    S1)
      cat <<'EOF'
# S1 - Bitmask only (old Shift+U repro)
gear 101
parking_brake true
speed 0
restrict all
sleep 2
EOF
      ;;
    S2)
      cat <<'EOF'
# S2 - Real-car driving composite (physical order: brake -> gear -> speed -> restrict)
parking_brake false
gear 100
speed 3
sleep 1
speed 10
restrict all
sleep 2
EOF
      ;;
    S2-rev)
      cat <<'EOF'
# S2-rev - Real-car driving composite (reverse order: restrict -> speed -> gear -> brake)
restrict all
speed 10
gear 100
parking_brake false
sleep 2
EOF
      ;;
    S3)
      cat <<'EOF'
# S3 - Stopped in Drive (traffic light)
parking_brake false
gear 100
speed 0
restrict all
sleep 2
EOF
      ;;
    S4)
      cat <<'EOF'
# S4 - Recovery to parked (latch check, immediately after S2)
speed 0
gear 101
parking_brake true
restrict none
sleep 2
EOF
      ;;
    ablations)
      cat <<'EOF'
# Ablations from S2 (one variable back to parked at a time; re-assert S2 baseline before A1)
parking_brake false
gear 100
speed 10
restrict all
sleep 2
# A1: only gear parked
restrict all
gear 101
parking_brake false
speed 10
sleep 2
# A2: only parking brake engaged
restrict all
gear 100
parking_brake true
speed 10
sleep 2
# A3: only speed 0 (= S3)
restrict all
gear 100
parking_brake false
speed 0
sleep 2
# A4: only driving-status bitmask cleared
restrict none
gear 100
parking_brake false
speed 10
sleep 2
EOF
      ;;
    cold-start)
      cat <<'EOF'
# Cold-start S2 (H3 latch/timing check: reconnect DHU after force-stopping gearhead, then apply immediately)
parking_brake false
gear 100
speed 3
sleep 1
speed 10
restrict all
sleep 2
EOF
      ;;
    gps)
      cat <<'EOF'
# Optional GPS cross-check (moving location fix with speed = 10 m/s; coarse logged only)
location 0.0 0.0 5.0 0.0 10.0 0.0
sleep 2
EOF
      ;;
    all)
      emit_state S0
      emit_state S1
      emit_state S2
      emit_state S4
      emit_state S2-rev
      emit_state S3
      emit_state ablations
      emit_state gps
      ;;
    *)
      echo "ERROR: unknown state '$state'" >&2
      usage 2
      ;;
  esac
}

case "${1:-}" in
  -h|--help|"")
    usage 0
    ;;
  --verify-config)
    verify_sensors_ini "$ROOT/dhu_config/config_moving_sensors.ini"
    verify_sensors_ini "$DHU_DIR/$DHU_CONFIG"
    ;;
  --emit-commands)
    emit_state "${2:-all}"
    ;;
  --write-script)
    out="${2:?output path required}"
    state="${3:-all}"
    emit_state "$state" | grep -v '^#' > "$out"
    echo "Wrote DHU command script: $out ($(wc -l < "$out" | tr -d ' ') lines)"
    ;;
  *)
    usage 2
    ;;
esac
