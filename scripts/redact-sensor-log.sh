#!/usr/bin/env bash
# Redact and verify AA Keyboard Unlock diagnostic logs before sharing.
#
# Usage:
#   ./scripts/redact-sensor-log.sh <input.log> <output.redacted.log>
#   ./scripts/redact-sensor-log.sh --check <file.log>
#
# Policy (Phase 1 / #4): zero raw GPS coordinates, VINs, hardware serials,
# MAC/SSIDs, account IDs/emails, or local user home paths.
set -euo pipefail

usage() {
  sed -n '1,10p' "$0"
  exit "${1:-0}"
}

if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
  usage 0
elif [[ "${1:-}" == "--check" ]]; then
  TARGET="${2:-}"
  [[ -n "$TARGET" && -f "$TARGET" ]] || { echo "ERROR: file not found: ${TARGET:-<empty>}" >&2; usage 2; }
else
  IN_FILE="${1:-}"
  OUT_FILE="${2:-}"
  [[ -n "$IN_FILE" && -f "$IN_FILE" && -n "$OUT_FILE" ]] || usage 2
  perl -pe '
    s#/Users/[^/\s]+#/Users/<REDACTED>#g;
    s#/home/[^/\s]+#/home/<REDACTED>#g;
    s/[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}/<REDACTED_EMAIL>/g;
    s/([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}/<REDACTED_MAC>/g;
    s/\b((?:lat|latitude|lon|lng|longitude)[=:\s]+)-?[0-9]{1,3}\.[0-9]{3,}/${1}<REDACTED_COORD>/ig;
    s/(Location\[[^\]\d\-]*)-?[0-9]{1,3}\.[0-9]{3,},\s*-?[0-9]{1,3}\.[0-9]{3,}/${1}<REDACTED_COORD>/ig;
    s/\b(location\s+)-?[0-9]{1,3}\.[0-9]+\s+-?[0-9]{1,3}\.[0-9]+/${1}<REDACTED_COORD>/ig;
    s/\b((?:ssid|bssid|vin|serial|serialno|ro\.serialno)[=:\s]+)[^\s,;)]+/${1}<REDACTED>/ig;
  ' "$IN_FILE" > "$OUT_FILE"
  TARGET="$OUT_FILE"
fi

violations=0
check_pattern() {
  local label="$1"
  local pattern="$2"
  local hits
  hits=$(perl -ne "print \"\$.: \$_\" if m{$pattern}i" "$TARGET" | head -5 || true)
  if [[ -n "$hits" ]]; then
    echo "FAIL [redaction:$label] found in $TARGET:" >&2
    echo "$hits" >&2
    violations=$((violations + 1))
  fi
}

check_pattern "local_home_path" '/(?:Users|home)/(?!<REDACTED>)[^/\s]+'
check_pattern "email_or_account" '[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}'
check_pattern "mac_address" '([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}'
check_pattern "prefixed_lat_lon" '\b(?:lat|latitude|lon|lng|longitude)[=:\s]+-?[0-9]{1,3}\.[0-9]{3,}'
check_pattern "android_location_coords" 'Location\[[^\]]*-?[0-9]{1,3}\.[0-9]{3,},\s*-?[0-9]{1,3}\.[0-9]{3,}'
check_pattern "dhu_location_coords" '\blocation\s+-?[0-9]{1,3}\.[0-9]+\s+-?[0-9]{1,3}\.[0-9]+'
check_pattern "vin_serial_ssid" '\b(?:ssid|bssid|vin|serial|serialno|ro\.serialno)[=:\s]+(?!<REDACTED>)[^\s,;)]+'

if [[ "$violations" -gt 0 ]]; then
  echo "REDACTION CHECK FAILED ($violations category hit(s)) on $TARGET" >&2
  exit 1
fi

echo "PASS: redaction check clean ($TARGET)"
