#!/usr/bin/env bash
# AA_keyboard_unlock ephemeral artifact roots (gitignored under workspace .cursor).
#
# Usage:
#   source "$(dirname "$0")/project-tmp.sh"
#   mkdir -p "$AA_KU_TMP/apk" "$AA_KU_LOG_DIR/maps-regression"
#
# Override: AA_KU_TMP=/path/to/custom/tmp  AA_KU_LOG_DIR=/path/to/custom/logs
_aa_ku_project_tmp_init() {
  if [[ -n "${AA_KU_TMP:-}" && -n "${AA_KU_LOG_DIR:-}" ]]; then
    return 0
  fi
  local repo_root
  repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
  local workspace_root
  workspace_root="$(cd "$repo_root/../.." && pwd)"
  local project_dir="$workspace_root/.cursor/projects/AA_keyboard_unlock"
  AA_KU_TMP="${AA_KU_TMP:-$project_dir/tmp}"
  AA_KU_LOG_DIR="${AA_KU_LOG_DIR:-$project_dir/logs}"
  export AA_KU_TMP AA_KU_LOG_DIR
}

_aa_ku_project_tmp_init
AA_KU_APK_DIR="${AA_KU_APK_DIR:-$AA_KU_TMP/apk}"
export AA_KU_APK_DIR
