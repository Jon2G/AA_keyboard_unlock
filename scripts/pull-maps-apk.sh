#!/usr/bin/env bash
# Archive the Maps APK currently installed on the device.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
exec "$ROOT/scripts/pull-target-apk.sh" com.google.android.apps.maps maps
