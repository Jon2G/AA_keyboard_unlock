#!/usr/bin/env bash
# Emit GitHub release notes for VERSION from CHANGELOG.md (version-specific section only).
set -euo pipefail

VERSION="${1:?usage: extract-changelog-release-notes.sh <version> [changelog-path]}"
CHANGELOG="${2:-CHANGELOG.md}"
REPO_SLUG="${GITHUB_REPOSITORY:-ptewee/AA_keyboard_unlock}"

if [[ ! -f "$CHANGELOG" ]]; then
  echo "CHANGELOG not found: $CHANGELOG" >&2
  exit 1
fi

section="$(awk -v ver="$VERSION" '
  /^## \[/ {
    if (capture) exit
    if ($0 ~ "^## \\[" ver "\\]") capture = 1
  }
  capture { print }
' "$CHANGELOG")"

if [[ -z "$section" ]]; then
  echo "No CHANGELOG section for version $VERSION" >&2
  exit 1
fi

cat <<EOF
$section

### Install

- **Release:** \`aa-keyboard-unlock-${VERSION}.apk\`
- **Logging:** \`aa-keyboard-unlock-${VERSION}-log.apk\` (verbose MAPS-DRIVE traces)

Full project history: [CHANGELOG](https://github.com/${REPO_SLUG}/blob/main/CHANGELOG.md).
EOF