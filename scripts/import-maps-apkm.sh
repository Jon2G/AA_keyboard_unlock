#!/usr/bin/env bash
# Import a Maps APKM bundle (APKMirror) into tmp/apk with AVD-friendly splits.
#
# Extracts base + split_config.arm64_v8a + split_config.en + split_config.xxhdpi
# (matches Pixel 10 / emulator Play image).
#
# Usage:
#   ./scripts/import-maps-apkm.sh ~/Downloads/com.google.android.apps.maps_26.33.00....apkm
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=project-tmp.sh
source "$ROOT/scripts/project-tmp.sh"

APKM="${1:-}"
if [[ -z "$APKM" || ! -f "$APKM" ]]; then
  echo "Usage: $0 path/to/maps....apkm" >&2
  exit 2
fi

OUT_DIR="$AA_KU_APK_DIR"
MANIFEST="$OUT_DIR/maps-manifest.json"
mkdir -p "$OUT_DIR"

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

unzip -q "$APKM" -d "$WORK"

if [[ ! -f "$WORK/base.apk" ]]; then
  echo "ERROR: no base.apk inside APKM" >&2
  exit 1
fi

# aapt may exit non-zero (e.g. missing icon ref) while still printing package line; do not pipefail on it.
BADGING=$(aapt dump badging "$WORK/base.apk" 2>/dev/null || true)
VERSION_CODE=$(printf '%s\n' "$BADGING" | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" | head -1)
VERSION_NAME=$(printf '%s\n' "$BADGING" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -1)
if [[ -z "$VERSION_CODE" || -z "$VERSION_NAME" ]]; then
  echo "ERROR: could not read version from base.apk (install Android build-tools / aapt)" >&2
  exit 1
fi

SAFE_NAME="${VERSION_NAME//[^a-zA-Z0-9._-]/_}"
PREFIX="maps-${SAFE_NAME}-${VERSION_CODE}"

SPLITS=(split_config.arm64_v8a split_config.en split_config.xxhdpi)
SPLIT_FILES=()

cp "$WORK/base.apk" "$OUT_DIR/${PREFIX}-base.apk"
echo "Archived base -> ${PREFIX}-base.apk"

for split in "${SPLITS[@]}"; do
  src="$WORK/${split}.apk"
  if [[ ! -f "$src" ]]; then
    echo "ERROR: missing $split.apk in bundle" >&2
    exit 1
  fi
  dest="${PREFIX}-${split}.apk"
  cp "$src" "$OUT_DIR/$dest"
  SPLIT_FILES+=("$dest")
  echo "Archived split -> $dest"
done

python3 - "$MANIFEST" "$VERSION_NAME" "$VERSION_CODE" "${PREFIX}-base.apk" "${SPLIT_FILES[@]}" <<'PY'
import json, sys, datetime
path, vname, vcode, base = sys.argv[1:5]
splits = sys.argv[5:]
with open(path) as f:
    data = json.load(f)
entries = data.setdefault("entries", [])
entry = None
for e in entries:
    if e.get("package") == "com.google.android.apps.maps" and str(e.get("versionCode")) == str(vcode):
        entry = e
        break
if entry is None:
    # Match by major version prefix if versionCode changed (e.g. re-imported APKM)
    major = vname.split(".")[0:2]
    for e in entries:
        vn = e.get("versionName", "")
        if e.get("package") == "com.google.android.apps.maps" and vn.startswith(".".join(major)):
            entry = e
            break
if entry is None:
    entry = {
        "package": "com.google.android.apps.maps",
        "versionName": vname,
        "versionCode": int(vcode),
        "file": base,
        "archivedAt": datetime.date.today().isoformat(),
        "keyboardStatus": "untested",
        "aaVersion": "17.4",
        "notes": f"imported from APKM; {len(splits)} AVD split(s)",
    }
    entries.append(entry)
else:
    entry["file"] = base
    entry["versionName"] = vname
    entry["versionCode"] = int(vcode)
    entry["archivedAt"] = datetime.date.today().isoformat()
    entry["notes"] = f"imported from APKM {datetime.date.today().isoformat()}; {len(splits)} AVD split(s)"
entry["splits"] = splits
with open(path, "w") as f:
    json.dump(data, f, indent=2)
    f.write("\n")
print(f"Updated manifest: {path} (versionCode={vcode})")
PY

echo "Done. Install with:"
echo "  ANDROID_SERIAL=emulator-5554 ./scripts/install-maps-apk.sh ${PREFIX}-base.apk"
