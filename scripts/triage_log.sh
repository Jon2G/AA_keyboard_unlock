#!/usr/bin/env bash
# Triage AA Keyboard Unlock LSPosed module logs.
# Usage: ./scripts/triage_log.sh path/to/modules_*.log
set -euo pipefail

LOG="${1:-}"
if [[ -z "$LOG" || ! -f "$LOG" ]]; then
  echo "Usage: $0 path/to/modules_*.log"
  exit 1
fi

echo "== AA Keyboard Unlock log triage =="
echo "File: $LOG"
echo "Lines: $(wc -l < "$LOG")"
echo ""

version=$(grep -o 'AAKeyboardUnlock v[0-9]*' "$LOG" | tail -1 || true)
echo "Module build: ${version:-UNKNOWN}"
debug_on=$(grep -c 'debug=true' "$LOG" 2>/dev/null | head -1 || true)
debug_on=${debug_on:-0}
if [[ "$debug_on" -eq 0 ]]; then
  echo "NOTE: Install the logging APK (build=logging or debug) for MAPS-DRIVE-* traces."
fi
echo ""

section() { echo ""; echo "--- $1 ---"; }

pass=0
fail=0
warn=0

section "Install / hook health"
grep -E '\[INSTALL\]|\[GH-INSTALL\]|\[MAPS-INSTALL\]' "$LOG" | tail -5 || echo "(none)"

section "Gearhead keyboard unlock (external Car apps)"
grep -E 'xcu\.h|xdl\.d|xdb\.onStart|forced c=false|gxy\.d\(\)|lgz\.a\(\) forced true' "$LOG" | tail -10 || echo "(none)"

section "Sensor ingress diagnostic (GH-DIAG-*)"
diag_init=$(grep -c '\[GH-DIAG-INIT\]' "$LOG" 2>/dev/null || true)
diag_sensor=$(grep -c '\[GH-DIAG-SENSOR\]' "$LOG" 2>/dev/null || true)
diag_consumer=$(grep -c '\[GH-DIAG-CONSUMER\]' "$LOG" 2>/dev/null || true)
if [[ "${diag_init:-0}" -gt 0 || "${diag_sensor:-0}" -gt 0 || "${diag_consumer:-0}" -gt 0 ]]; then
  echo "Counts: init=${diag_init:-0} sensor_events=${diag_sensor:-0} consumer_events=${diag_consumer:-0}"
  grep '\[GH-DIAG-INIT\]' "$LOG" | tail -5 || true
  echo "Unique raw sensor IDs observed:"
  grep '\[GH-DIAG-SENSOR\]' "$LOG" | grep -oE 'proc=[^ ]+ via=[^ ]+ rawId=[0-9]+' | sort | uniq -c | sort -rn || true
  echo "Recent sensor events:"
  grep '\[GH-DIAG-SENSOR\]' "$LOG" | tail -15 || true
  echo "Recent consumer events:"
  grep '\[GH-DIAG-CONSUMER\]' "$LOG" | tail -10 || true
else
  echo "(none — enable sensor_diagnostic=1 on a debug/logging build for Phase 1 traces)"
fi

section "Maps driving instrumentation (logging build required)"
grep -E 'MAPS-DRIVE-00[0-9]|MAPS-DRIVE-01[0-2]|MAPS-DRIVE-020' "$LOG" | tail -30 || echo "(none — install logging APK and reopen Maps)"

drive_010_empty=$(grep -c 'MAPS-DRIVE-010.*WARN signature scan found no primary targets' "$LOG" 2>/dev/null || true)
drive_011_headers=$(grep -c 'MAPS-DRIVE-011.*search header taps:' "$LOG" 2>/dev/null || true)
drive_012=$(grep -c 'MAPS-DRIVE-012.*bindings' "$LOG" 2>/dev/null || true)
maps_004_bind=$(grep -c 'MAPS-004.*rek.*bind failed\|MAPS-004.*rek bind failed' "$LOG" 2>/dev/null || true)
dex_eacces=$(grep -c 'apk dex extract failed.*EACCES\|Permission denied' "$LOG" 2>/dev/null || true)

section "Startup profiling (debug / logging build)"
startup_lines=$(grep -E '\[(STARTUP-001|GH-STARTUP-001)\]' "$LOG" 2>/dev/null || true)
if [[ -n "$startup_lines" ]]; then
  echo "$startup_lines" | tail -10
  slow_startup=$(echo "$startup_lines" | grep -E 'total=[0-9]{4,}ms|discover=[0-9]{4,}ms|scan=[1-9][0-9]{3,}ms' || true)
  if [[ -n "$slow_startup" ]]; then
    echo ""
    echo "WARN: slow startup phase(s) detected (>=1000ms):"
    echo "$slow_startup" | tail -5
    warn=$((warn + 1))
  fi
  warm_hits=$(echo "$startup_lines" | grep -c 'cache=HIT\|cache=MEMO' || true)
  cold_miss=$(echo "$startup_lines" | grep -c 'cache=MISS\|cache=DEFERRED' || true)
  echo ""
  echo "Startup samples: cache_hit_or_memo=${warm_hits:-0} miss_or_deferred=${cold_miss:-0}"
  fast_enrich=$(echo "$startup_lines" | grep -c 'enrich_fast_path=yes' || true)
  if [[ "${fast_enrich:-0}" -gt 0 ]]; then
    echo "INFO: enrich fast path used x$fast_enrich"
  fi
else
  echo "(none — install debug or logging APK and relaunch Maps/Gearhead)"
fi

count_in_log() {
  local pattern="$1"
  local n
  n=$(grep -c "$pattern" "$LOG" 2>/dev/null || true)
  echo "${n:-0}"
}

drive_audit=$(count_in_log 'MAPS-DRIVE-003')
drive_voice=$(count_in_log 'MAPS-DRIVE-008.*voiceOnly\|MAPS-DRIVE-001.*voice-only')
drive_search=$(count_in_log 'MAPS-DRIVE-009\|MAPS-DRIVE-008.*searchHint')
drive_qha=$(count_in_log 'MAPS-DRIVE-005.*qha constructed')
drive_fields=$(count_in_log 'MAPS-DRIVE-007')

section "Pass/fail summary"

if grep -q '\[MAPS-INSTALL\]' "$LOG"; then
  echo "PASS: Maps hooks installed ([MAPS-INSTALL])"
  pass=$((pass + 1))
else
  echo "FAIL: no [MAPS-INSTALL] — scope Maps in LSPosed"
  fail=$((fail + 1))
fi

if [[ "${drive_010_empty:-0}" -gt 0 ]]; then
  echo "FAIL: MAPS-DRIVE-010 empty discovery — no primary targets (x$drive_010_empty)"
  fail=$((fail + 1))
elif [[ "${drive_011_headers:-0}" -gt 0 ]]; then
  echo "PASS: MAPS-DRIVE-011 search header taps discovered (x$drive_011_headers)"
  pass=$((pass + 1))
  grep 'MAPS-DRIVE-011.*search header taps:' "$LOG" | tail -1
elif grep -q 'MAPS-DRIVE-010.*signature scan' "$LOG"; then
  echo "WARN: signature scan ran but no MAPS-DRIVE-011 header taps — check dex merge / schema"
  warn=$((warn + 1))
fi

if [[ "${drive_012:-0}" -gt 0 ]]; then
  echo "PASS: MAPS-DRIVE-012 binding summary present (x$drive_012)"
  pass=$((pass + 1))
  grep 'MAPS-DRIVE-012.*bindings' "$LOG" | tail -1
fi

if [[ "${maps_004_bind:-0}" -gt 0 ]]; then
  echo "FAIL: MAPS-004 rek bind failed (x$maps_004_bind)"
  fail=$((fail + 1))
  grep 'MAPS-004.*bind failed' "$LOG" | tail -3
fi

if [[ "${dex_eacces:-0}" -gt 0 ]]; then
  echo "FAIL: dex extract permission denied (x$dex_eacces) — discovery scan incomplete"
  fail=$((fail + 1))
fi

if grep -q '\[GH-INSTALL\]' "$LOG"; then
  echo "PASS: Gearhead hooks installed ([GH-INSTALL])"
  pass=$((pass + 1))
else
  echo "FAIL: no [GH-INSTALL] — scope gearhead in LSPosed"
  fail=$((fail + 1))
fi

if [[ "$drive_audit" -gt 0 ]]; then
  echo "PASS: MAPS-DRIVE-003 install audit present (x$drive_audit)"
  pass=$((pass + 1))
  grep 'MAPS-DRIVE-003' "$LOG" | tail -1
elif grep -q 'debug=false' "$LOG"; then
  echo "WARN: no MAPS-DRIVE-003 — install logging APK and relaunch Maps"
  warn=$((warn + 1))
else
  echo "WARN: no MAPS-DRIVE-003 — open Maps on AA with logging APK installed"
  warn=$((warn + 1))
fi

if [[ "$drive_qha" -gt 0 ]]; then
  echo "INFO: qha constructed x$drive_qha — compare driving vs parked sessions"
  grep 'MAPS-DRIVE-005.*qha' "$LOG" | tail -3
fi

if [[ "$drive_fields" -gt 0 ]]; then
  echo "INFO: MAPS-DRIVE-007 field dumps x$drive_fields"
fi

if [[ "$drive_voice" -gt 0 ]] && [[ "$drive_search" -eq 0 ]]; then
  echo "INFO: voice-only resources loaded (driving-like) x$drive_voice"
  grep -E 'MAPS-DRIVE-008.*voiceOnly|MAPS-DRIVE-001.*voice-only' "$LOG" | tail -3
elif [[ "$drive_search" -gt 0 ]] && [[ "$drive_voice" -eq 0 ]]; then
  echo "INFO: search-hint resources loaded (parked-like) x$drive_search"
  grep -E 'MAPS-DRIVE-009|MAPS-DRIVE-008.*searchHint' "$LOG" | tail -3
elif [[ "$drive_voice" -gt 0 ]] && [[ "$drive_search" -gt 0 ]]; then
  echo "INFO: both voice-only and search-hint seen — compare timestamps with DHU driving toggle"
fi

if grep -qE 'GH-MAPS-00|kcw\.k\(10\)|GH-KBD-00|MAPS-HINT-001|GH-HINT-001' "$LOG"; then
  echo "WARN: legacy Maps keyboard/overlay/hint lines present — expect none after driving-trace pivot"
  warn=$((warn + 1))
fi

section "Phone vs car hook activity"
ghost_ctx=$(count_in_log 'MAPS-CAR-CTX.*GhostActivity resumed')
main_behavioral=$(
  grep -E '\(com\.google\.android\.apps\.maps\)\[.*\[(MAPS-DRIVE-006|MAPS-001|MAPS-MIC-001)\]' "$LOG" 2>/dev/null || true
)

if [[ -n "$main_behavioral" ]]; then
  if [[ "$ghost_ctx" -eq 0 ]]; then
    echo "FAIL: behavioral Maps hooks in main process without GhostActivity — phone UI may be hooked"
    echo "$main_behavioral" | tail -3
    fail=$((fail + 1))
  else
    echo "PASS: main-process behavioral hooks only while GhostActivity tracked"
    pass=$((pass + 1))
  fi
fi

if grep -q 'skipped auxiliary process' "$LOG"; then
  echo "PASS: auxiliary Maps processes skipped at install"
  pass=$((pass + 1))
fi

if grep -q 'MAPS-CAR-CTX' "$LOG"; then
  echo "INFO: projected UI lifecycle tracking present (MAPS-CAR-CTX)"
fi

echo ""
echo "Checks passed: $pass  failures: $fail  warnings: $warn"
echo ""
echo "Capture tip: toggle DHU driving/parked, wait for search bar, do not tap search."
echo "Compare MAPS-DRIVE-005/007/008 (driving) vs MAPS-DRIVE-009 (parked)."
echo "See docs/TESTING_STRATEGY.md test H and docs/maps_hook_targets.md."

if [[ "$fail" -gt 0 ]]; then
  exit 1
fi
exit 0
