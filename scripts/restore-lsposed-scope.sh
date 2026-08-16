#!/usr/bin/env bash
# Restore LSPosed module enable + scope for AA_keyboard_unlock on a rooted adb target.
# Root Maps uninstall during sideload can drop Maps from active scope until re-applied + reboot.
#
# Usage:
#   ANDROID_SERIAL=emulator-5554 ./scripts/restore-lsposed-scope.sh
#   ANDROID_SERIAL=emulator-5554 ./scripts/restore-lsposed-scope.sh --no-reboot
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MODULE_PKG="com.jon2g.aa_keyboard_unlock"
GEARHEAD_PKG="com.google.android.projection.gearhead"
MAPS_PKG="com.google.android.apps.maps"
LSPD_CONFIG="/data/adb/lspd/config"
REBOOT=true

export PATH="${ANDROID_SDK_ROOT:-$HOME/android/android-sdk}/platform-tools:$PATH"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --no-reboot) REBOOT=false; shift ;;
    -h|--help)
      sed -n '1,8p' "$0"
      exit 0
      ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

adb_cmd() {
  if [[ -n "${ANDROID_SERIAL:-}" ]]; then
    adb -s "$ANDROID_SERIAL" "$@"
  else
    adb "$@"
  fi
}

has_adb_root() {
  adb_cmd shell su -c "id" 2>/dev/null | grep -q 'uid=0(root)'
}

ensure_zygisk_loaded() {
  local bridge
  bridge="$(adb_cmd shell getprop ro.dalvik.vm.native.bridge 2>/dev/null | tr -d '\r')"
  if [[ "$bridge" != "libzygisk.so" ]]; then
    echo "Restarting zygote so LSPosed loads (native.bridge=$bridge)..."
    adb_cmd shell su -c "setprop ctl.restart zygote" >/dev/null 2>&1 || true
    sleep 10
  fi
}

if ! command -v adb >/dev/null 2>&1; then
  echo "ERROR: adb not found" >&2
  exit 1
fi
if ! has_adb_root; then
  echo "ERROR: adb root (su) required" >&2
  exit 1
fi
if ! command -v sqlite3 >/dev/null 2>&1; then
  echo "ERROR: host sqlite3 required" >&2
  exit 1
fi

WORK="$(mktemp -d "${TMPDIR:-/tmp}/lspd-scope.XXXXXX")"
cleanup() { rm -rf "$WORK"; }
trap cleanup EXIT

echo "Pulling LSPosed config from device..."
for f in modules_config.db modules_config.db-shm modules_config.db-wal; do
  if adb_cmd shell su -c "test -f $LSPD_CONFIG/$f && echo yes" 2>/dev/null | grep -q yes; then
    adb_cmd shell su -c "cat $LSPD_CONFIG/$f" > "$WORK/$f"
  fi
done

MODULE_APK="$(adb_cmd shell pm path "$MODULE_PKG" 2>/dev/null | head -1 | sed 's/package://' | tr -d '\r')"
if [[ -z "$MODULE_APK" ]]; then
  echo "ERROR: $MODULE_PKG not installed" >&2
  exit 1
fi

python3 - "$WORK" "$MODULE_PKG" "$GEARHEAD_PKG" "$MAPS_PKG" "$MODULE_APK" <<'PY'
import sqlite3
import sys
from pathlib import Path

work, module, gearhead, maps, module_apk_cli = sys.argv[1:6]
db_path = Path(work) / "modules_config.db"
if not db_path.exists():
    raise SystemExit("ERROR: modules_config.db missing on device")

conn = sqlite3.connect(db_path)
version = conn.execute("PRAGMA user_version").fetchone()[0]
tables = {row[0] for row in conn.execute(
    "SELECT name FROM sqlite_master WHERE type='table'"
)}
required = {"modules", "modules_state", "scope", "module_configs", "lspd_configs", "app_configs"}
missing = required - tables
if version != 101 or missing:
    raise SystemExit(
        f"ERROR: LSPosed DB schema unsupported (user_version={version}, missing={sorted(missing)}). "
        "Use LSPosed Manager to enable scope instead of patching DB."
    )

cur = conn.cursor()
cur.execute(
    "INSERT OR REPLACE INTO modules (module_pkg_name, apk_path) VALUES ('lspd', ?)",
    ("/data/adb/modules/zygisk_lsposed/manager.apk",),
)
cur.execute(
    "INSERT OR REPLACE INTO modules (module_pkg_name, apk_path) VALUES (?, ?)",
    (module, module_apk_cli),
)
cur.execute(
    "INSERT INTO modules_state (module_pkg_name, user_id, enabled, scope_request_blocked) "
    "VALUES (?, 0, 1, 0) "
    "ON CONFLICT(module_pkg_name, user_id) DO UPDATE SET enabled=1",
    (module,),
)
for app in (gearhead, maps):
    cur.execute(
        "INSERT OR IGNORE INTO scope (module_pkg_name, app_pkg_name, user_id) VALUES (?, ?, 0)",
        (module, app),
    )

conn.commit()
rows = cur.execute(
    "SELECT module_pkg_name, app_pkg_name FROM scope WHERE module_pkg_name = ?",
    (module,),
).fetchall()
conn.execute("PRAGMA wal_checkpoint(FULL)")
conn.close()

print("Scope rows for module:")
for row in rows:
    print(f"  {row[0]} -> {row[1]}")
if len(rows) < 2:
    raise SystemExit("ERROR: expected gearhead + maps scope rows")
PY

echo "Pushing restored LSPosed config..."
adb_cmd push "$WORK/modules_config.db" /data/local/tmp/modules_config.db >/dev/null
adb_cmd shell su -c "cp $LSPD_CONFIG/modules_config.db $LSPD_CONFIG/modules_config.db.bak.\$(date +%s) 2>/dev/null || true"
adb_cmd shell su -c "rm -f $LSPD_CONFIG/modules_config.db-wal $LSPD_CONFIG/modules_config.db-shm"
adb_cmd shell su -c "cp /data/local/tmp/modules_config.db $LSPD_CONFIG/modules_config.db"
adb_cmd shell su -c "chmod 666 $LSPD_CONFIG/modules_config.db"
adb_cmd shell su -c "rm -f /data/local/tmp/modules_config.db"

if [[ "$REBOOT" == true ]]; then
  echo "Rebooting device so LSPosed reloads scope..."
  adb_cmd reboot
  echo "Waiting for device..."
  adb_cmd wait-for-device
  boot_ok=0
  for _ in $(seq 1 90); do
    if adb_cmd shell getprop sys.boot_completed 2>/dev/null | grep -q 1; then
      boot_ok=1
      break
    fi
    sleep 2
  done
  if [[ "$boot_ok" != 1 ]]; then
    echo "WARN: boot_completed not seen; continue manually if needed" >&2
  fi
  sleep 5
fi

ensure_zygisk_loaded

echo "Verifying Maps hooks..."
adb_cmd logcat -c >/dev/null 2>&1 || true
adb_cmd shell am force-stop "$MAPS_PKG" >/dev/null 2>&1 || true
sleep 1
adb_cmd shell monkey -p "$MAPS_PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || true
attempt=0
while (( attempt < 45 )); do
  if adb_cmd logcat -d -v time 2>/dev/null | grep -q '\[MAPS-INSTALL\]'; then
    echo "OK: [MAPS-INSTALL] present after scope restore"
    exit 0
  fi
  sleep 2
  ((attempt++))
done

echo "WARN: [MAPS-INSTALL] not seen yet — open LSPosed Manager, confirm scope, reboot once more." >&2
exit 1
