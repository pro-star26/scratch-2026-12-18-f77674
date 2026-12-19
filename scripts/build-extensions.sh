#!/bin/bash
# build-extensions.sh — the one way to make the two browser builds of the extension.
#
#   extension/            the single source (Edge/Chrome build as it is)
#   extension/firefox/    the Firefox overlay: browser.js (browser flag + words), content-snapchat-spoof.js,
#                         manifest-patch.json (how the Firefox manifest differs)
#
# It regenerates extension-firefox/ (never edit that folder by hand) and writes both store zips to fixed/:
#   fixed/focus-filter-suite-edge-<version>.zip      (Edge Add-ons)
#   fixed/focus-filter-suite-chrome-<version>.zip    (Chrome Web Store)
#   fixed/focus-filter-suite-firefox-<version>.zip   (addons.mozilla.org)
# Chrome and Edge get the same files: browser.js tells them apart at run time, and nothing in the manifest is
# Edge-only. The Chrome zip is its own file so each store gets its own upload; its contents are checked against
# the Chrome Web Store's limits below (description ≤ 132 characters, no remote code, no update_url or key).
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

# Icons (SUITE-SPEC §10): design/icons/*.svg is the one source. extension/suite-icons.js holds them inline, made here
# from those files; tests/icons-test.js fails if the two ever differ.
"$PY" -I - "$ROOT/design/icons" "$SRC/suite-icons.js" <<'PYEOF'
import json, os, re, sys
src, out = sys.argv[1], sys.argv[2]
icons = {}
for f in sorted(os.listdir(src)):
    if not f.endswith(".svg"): continue
    t = open(os.path.join(src, f), encoding="utf-8").read()
    m = re.search(r"<svg([^>]*)>(.*)</svg>", t, re.S)
    vb = re.search(r'viewBox="([^"]+)"', m.group(1)) if m else None
    if not m or not vb: sys.exit("not an svg with a viewBox: " + f)
    icons[f[:-4]] = [vb.group(1), re.sub(r"\s*\n\s*", "", m.group(2)).strip()]
body = ",\n".join("    " + json.dumps(k) + ": " + json.dumps(v) for k, v in icons.items())
js = """// suite-icons.js — made by scripts/build-extensions.sh from design/icons/*.svg (SUITE-SPEC.md §10). Do not edit:
// change the SVGs and run the script. name: [viewBox, the drawing], in currentColor.
(function (root) {
  "use strict";
  var ICONS = {
%s
  };
  var NS = "http://www.w3.org/2000/svg";
  // -> an <svg> element, hidden from screen readers (the control next to it carries the words)
  function svg(name, doc) {
    doc = doc || root.document;
    var s = doc.createElementNS(NS, "svg");
    var ic = ICONS[name] || ["0 0 20 20", ""];
    s.setAttribute("viewBox", ic[0]);
    s.setAttribute("aria-hidden", "true");
    s.setAttribute("focusable", "false");
    var inner = new root.DOMParser().parseFromString('<svg xmlns="' + NS + '">' + ic[1] + "</svg>", "image/svg+xml").documentElement;
    while (inner.firstChild) s.appendChild(doc.importNode(inner.firstChild, true)), inner.removeChild(inner.firstChild);
    return s;
  }
  root.FFSIcons = { ICONS: ICONS, svg: svg, has: function (n) { return Object.prototype.hasOwnProperty.call(ICONS, n); } };
})(typeof self !== "undefined" ? self : this);
""" % body
if not os.path.exists(out) or open(out, encoding="utf-8").read() != js:
    open(out, "w", encoding="utf-8").write(js)
PYEOF

# Files that belong to one build only.
EDGE_ONLY=(--exclude "/firefox/" --exclude "/_locales/" --exclude "/service-worker.js")
COMMON=(--exclude ".DS_Store" --exclude "*.zip" --exclude "README.md" --exclude "/tests/" --exclude "/STORE-NOTES.md")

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

# Chrome Web Store limits (the Edge build is the Chrome build): resolved description length, no update_url or key,
# and no script loaded from the web (Manifest V3 forbids remote code).
"$PY" -I - "$SRC" <<'PYEOF'
import json, os, re, sys
src = sys.argv[1]
m = json.load(open(os.path.join(src, "manifest.json")))
msgs = json.load(open(os.path.join(src, "_locales", "en", "messages.json")))
def res(v):
    mm = re.fullmatch(r"__MSG_(\w+)__", v or "")
    return msgs[mm.group(1)]["message"] if mm else v
bad = []
if len(res(m.get("description", ""))) > 132: bad.append("description is over 132 characters")
if len(res(m.get("name", ""))) > 75: bad.append("name is over 75 characters")
for k in ("update_url", "key"):
    if k in m: bad.append("manifest has " + k)
for d, _, fs in os.walk(src):
    if "/tests" in d or "/firefox" in d: continue
    for f in fs:
        if f.endswith((".html", ".js")):
            t = open(os.path.join(d, f), encoding="utf-8").read()
            if re.search(r"<script[^>]+src=[\"']https?:", t) or re.search(r"importScripts\([^)]*https?:", t):
                bad.append(f + " loads a script from the web")
if bad:
    sys.exit("Chrome Web Store: " + "; ".join(bad))
PYEOF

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
CHROME_ZIP="$OUT/focus-filter-suite-chrome-$VERSION.zip"
FF_ZIP="$OUT/focus-filter-suite-firefox-$VERSION.zip"
rm -f "$EDGE_ZIP" "$CHROME_ZIP" "$FF_ZIP"
rsync -a "${COMMON[@]}" --exclude "/firefox/" "$SRC/" "$STAGE/edge/"
(cd "$STAGE/edge" && zip -q -X -r "$EDGE_ZIP" . -x ".*" -x "STORE-NOTES.md")
(cd "$STAGE/edge" && zip -q -X -r "$CHROME_ZIP" . -x ".*" -x "STORE-NOTES.md")
(cd "$FF" && zip -q -X -r "$FF_ZIP" . -x ".*" -x "README.md")

echo "Edge:        $EDGE_ZIP"
echo "Chrome:      $CHROME_ZIP"
echo "Firefox:     $FF_ZIP"
echo "Regenerated: $FF"
