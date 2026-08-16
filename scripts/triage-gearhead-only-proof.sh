#!/usr/bin/env bash
# Triage gearhead-only proof capture (MAPS-PROOF-* + GH hooks, no Maps behavioral patches).
# Usage: ./scripts/triage-gearhead-only-proof.sh path/to/proof.log
set -euo pipefail

LOG="${1:-}"
if [[ -z "$LOG" || ! -f "$LOG" ]]; then
  echo "Usage: $0 path/to/proof.log"
  exit 1
fi

echo "== Gearhead-only proof triage =="
echo "File: $LOG"
echo "Lines: $(wc -l <"$LOG" | tr -d ' ')"
echo ""

count() {
  grep -c "$1" "$LOG" 2>/dev/null || echo 0
}

proof_mode=$(count 'MAPS-PROOF-001.*behavioral hooks DISABLED')
probe_install=$(count 'MAPS-PROOF-001.*downstream probe installed')
gh_install=$(count 'GH-INSTALL')
maps_behavioral_install=$(grep -c 'MAPS-INSTALL.*hooks installed' "$LOG" 2>/dev/null || echo 0)
probe_only=$(count 'probe-only hooks')
kur_driving_true=$(grep -c 'MAPS-PROOF-002.*driving=true' "$LOG" 2>/dev/null || echo 0)
kur_driving_false=$(grep -c 'MAPS-PROOF-002.*driving=false' "$LOG" 2>/dev/null || echo 0)
kbd_restrict_true=$(grep -c 'MAPS-PROOF-002.*isKeyboardRestricted=true' "$LOG" 2>/dev/null || echo 0)
kbd_restrict_false=$(grep -c 'MAPS-PROOF-002.*isKeyboardRestricted=false' "$LOG" 2>/dev/null || echo 0)
trt_restrict_true=$(grep -c 'MAPS-PROOF-002.*keyboardRestricted=true' "$LOG" 2>/dev/null || echo 0)
voice_hint=$(grep -c 'MAPS-PROOF-003.*voiceOnly=true' "$LOG" 2>/dev/null || echo 0)
maps_forced=$(grep -c 'forced driving=false\|forced isKeyboardRestricted=false\|MAPS-DRIVE-006' "$LOG" 2>/dev/null || echo 0)
gh_loc=$(grep -c 'loc\.q() forced true\|loc\.r() forced true\|Spoofing driving status' "$LOG" 2>/dev/null || echo 0)
rek_path=$(grep -c 'MAPS-PROOF-004.*rek bind\|MAPS-PROOF-004.*search tap' "$LOG" 2>/dev/null || echo 0)
gh_kbd=$(grep -c 'GH-KBD-002\|GH-MAPS-003\|stock projected keyboard' "$LOG" 2>/dev/null || echo 0)

section() { echo ""; echo "--- $1 ---"; }

section "Mode"
echo "proof_mode=$proof_mode probe_install=$probe_install probe_only=$probe_only"
echo "gh_install=$gh_install maps_full_install=$maps_behavioral_install maps_forced_patches=$maps_forced"
echo "gh_spoof_lines=$gh_loc rek_or_tap_probe=$rek_path gh_keyboard_open=$gh_kbd"

section "Stock downstream gates (unpatched — lower is better)"
echo "kur driving=true:  $kur_driving_true"
echo "kur driving=false: $kur_driving_false"
grep 'MAPS-PROOF-002.*stock kur' "$LOG" 2>/dev/null | tail -5 || echo "(none)"
echo ""
echo "header isKeyboardRestricted=true:  $kbd_restrict_true"
echo "header isKeyboardRestricted=false: $kbd_restrict_false"
grep 'MAPS-PROOF-002.*stock .* ctor' "$LOG" 2>/dev/null | tail -5 || echo "(none)"
echo ""
echo "trt keyboardRestricted=true lines: $trt_restrict_true"
grep 'MAPS-PROOF-002.*keyboardRestricted=' "$LOG" 2>/dev/null | tail -5 || echo "(none)"

section "Hint outcome"
echo "voiceOnly=true hints: $voice_hint"
grep 'MAPS-PROOF-003' "$LOG" 2>/dev/null | tail -5 || echo "(none)"

section "Verdict"
fail=0
pass=0

if [[ "${proof_mode:-0}" -lt 1 ]]; then
  echo "FAIL: MAPS-PROOF-001 proof mode not seen — set maps_behavioral_hooks=0 and restart Maps"
  fail=$((fail + 1))
else
  echo "PASS: proof mode active"
  pass=$((pass + 1))
fi

if [[ "${gh_install:-0}" -lt 1 ]]; then
  echo "FAIL: no GH-INSTALL — Gearhead hooks missing"
  fail=$((fail + 1))
else
  echo "PASS: Gearhead hooks installed"
  pass=$((pass + 1))
fi

if [[ "${maps_forced:-0}" -gt 0 ]]; then
  echo "FAIL: Maps behavioral patches still ran (forced driving=false / MAPS-DRIVE-006)"
  fail=$((fail + 1))
else
  echo "PASS: no Maps behavioral patch logs"
  pass=$((pass + 1))
fi

if [[ "${kur_driving_true:-0}" -gt 0 ]]; then
  echo "FAIL: stock kur saw driving=true — Gearhead did not clear Maps driving flag"
  fail=$((fail + 1))
elif [[ "${kur_driving_false:-0}" -gt 0 ]]; then
  echo "PASS: stock kur saw driving=false"
  pass=$((pass + 1))
else
  echo "WARN: no kur probe samples — tap Maps search during capture"
fi

if [[ "${kbd_restrict_true:-0}" -gt 0 ]]; then
  echo "FAIL: stock header ctor saw isKeyboardRestricted=true"
  fail=$((fail + 1))
elif [[ "${kbd_restrict_false:-0}" -gt 0 ]]; then
  echo "PASS: stock header ctor saw isKeyboardRestricted=false"
  pass=$((pass + 1))
fi

if [[ "${voice_hint:-0}" -gt 0 ]]; then
  echo "FAIL: stock hint still voice-only"
  fail=$((fail + 1))
elif grep -q 'MAPS-PROOF-003' "$LOG" 2>/dev/null; then
  echo "PASS: stock hint not voice-only (or probe saw normal search hint)"
  pass=$((pass + 1))
fi

if [[ "${trt_restrict_true:-0}" -gt 0 ]]; then
  echo "FAIL: trt/i still reports keyboard restricted"
  fail=$((fail + 1))
fi

echo ""
if [[ "$fail" -eq 0 ]] && [[ "${kur_driving_false:-0}" -gt 0 ]] && [[ "${voice_hint:-0}" -eq 0 ]]; then
  echo "OVERALL: PASS — Gearhead spoof alone clears observed Maps downstream gates"
  echo "Next: confirm QWERTY on DHU manually; if keyboard works, Maps dex hooks may be removable for driving detection."
  exit 0
elif [[ "$fail" -gt 0 ]]; then
  echo "OVERALL: FAIL ($fail checks) — Maps behavioral hooks still required for some gates"
  exit 1
else
  echo "OVERALL: INCONCLUSIVE — rerun capture with Maps search tap + Shift+U toggle"
  exit 2
fi
