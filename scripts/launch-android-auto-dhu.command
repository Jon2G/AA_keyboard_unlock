#!/bin/bash
set -euo pipefail
export PATH="$HOME/android/android-sdk/platform-tools:$PATH"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/scripts/project-tmp.sh"
# shellcheck source=/dev/null
source "$ROOT/scripts/dhu-common.sh"

mkdir -p "$AA_KU_TMP"
LOG="$AA_KU_TMP/dhu-launch.log"

{
  echo "== Android Auto Desktop Head Unit $(date -Iseconds) =="
  prepare_dhu_session
  run_desktop_head_unit
} 2>&1 | tee -a "$LOG"
