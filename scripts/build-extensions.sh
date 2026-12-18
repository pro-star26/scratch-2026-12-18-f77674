#!/bin/bash
# build-extensions.sh — the one way to make the two browser builds of the extension.
#
#   extension/            the single source (Edge/Chrome build as it is)
#   extension/firefox/    the Firefox overlay: browser.js (browser flag + words), content-snapchat-spoof.js,
#                         manifest-patch.json (how the Firefox manifest differs)
#
# It regenerates extension-firefox/ (never edit that folder by hand) and writes both store zips to fixed/:
#   fixed/focus-filter-suite-edge-<version>.zip      (Edge Add-ons / Chrome Web Store)
#   fixed/focus-filter-suite-firefox-<version>.zip   (addons.mozilla.org)
# Needs only bash, rsync, zip and /usr/bin/python3 (all part of macOS).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/extension"
FF="$ROOT/extension-firefox"
OUT="$ROOT/fixed"
PY="/usr/bin/python3"

[ -f "$SRC/manifest.json" ] || { echo "No extension/manifest.json" >&2; exit 1; }
[ -d "$SRC/firefox" ] || { echo "No extension/firefox overlay" >&2; exit 1; }
"$PY" -I -c 'import json,sys; json.load(open(sys.argv[1]))' "$SRC/manifest.json"
VERSION="$("$PY" -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["version"])' "$SRC/manifest.json")"

# Files that belong to one build only.
EDGE_ONLY=(--exclude "/firefox/" --exclude "/_locales/" --exclude "/service-worker.js")
COMMON=(--exclude ".DS_Store" --exclude "*.zip" --exclude "README.md" --exclude "/tests/")

# ---- extension-firefox/: the source, minus Edge-only files, plus the overlay
STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
rsync -a "${COMMON[@]}" "${EDGE_ONLY[@]}" "$SRC/" "$STAGE/firefox/"
rsync -a --exclude "manifest-patch.json" --exclude ".DS_Store" "$SRC/firefox/" "$STAGE/firefox/"
"$PY" -I "$ROOT/scripts/firefox-manifest.py" "$SRC" "$STAGE/firefox/manifest.json"
FF_VERSION="$("$PY" -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["version"])' "$STAGE/firefox/manifest.json")"
[ "$FF_VERSION" = "$VERSION" ] || { echo "Version mismatch: $VERSION vs $FF_VERSION" >&2; exit 1; }
# every file a manifest names must exist
for b in "$SRC" "$STAGE/firefox"; do
  "$PY" -I - "$b" <<'PYEOF'
import json, os, sys
b = sys.argv[1]
m = json.load(open(os.path.join(b, "manifest.json")))
names = []
bg = m.get("background", {})
names += bg.get("scripts", []) + ([bg["service_worker"]] if "service_worker" in bg else [])
for e in m.get("content_scripts", []):
    names += e.get("js", []) + e.get("css", [])
names += list(m.get("icons", {}).values()) + [m.get("options_ui", {}).get("page", ""), m.get("action", {}).get("default_popup", "")]
missing = [n for n in names if n and not os.path.exists(os.path.join(b, n))]
if missing:
    sys.exit("missing in " + b + ": " + ", ".join(sorted(set(missing))))
PYEOF
done

rm -rf "$FF"
mkdir -p "$FF"
rsync -a "$STAGE/firefox/" "$FF/"
cat > "$FF/README.md" <<'MD'
# extension-firefox/ is generated

Do not edit this folder. It is made by `scripts/build-extensions.sh` from `extension/` (the one source) and the
Firefox overlay in `extension/firefox/`. Change those, then run the script.
MD

# ---- zips (the generated README is left out of the store zip)
mkdir -p "$OUT"
EDGE_ZIP="$OUT/focus-filter-suite-edge-$VERSION.zip"
FF_ZIP="$OUT/focus-filter-suite-firefox-$VERSION.zip"
rm -f "$EDGE_ZIP" "$FF_ZIP"
rsync -a "${COMMON[@]}" --exclude "/firefox/" "$SRC/" "$STAGE/edge/"
(cd "$STAGE/edge" && zip -q -X -r "$EDGE_ZIP" . -x ".*")
(cd "$FF" && zip -q -X -r "$FF_ZIP" . -x ".*" -x "README.md")

echo "Edge/Chrome: $EDGE_ZIP"
echo "Firefox:     $FF_ZIP"
echo "Regenerated: $FF"
