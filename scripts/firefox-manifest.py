#!/usr/bin/python3 -I
"""Write the Firefox manifest: extension/manifest.json with extension/firefox/manifest-patch.json applied.

Usage: firefox-manifest.py <extension dir> <output manifest.json>
Background scripts come from the importScripts() list in service-worker.js, so Edge and Firefox load the same
files in the same order. Key order follows the Edge manifest, so a diff against the old hand-written copy is small.
"""
import json, os, re, sys

src, out = sys.argv[1], sys.argv[2]
with open(os.path.join(src, "manifest.json")) as f:
    m = json.load(f)
with open(os.path.join(src, "firefox", "manifest-patch.json")) as f:
    patch = json.load(f)

loc = patch.get("resolve_locale")
if loc:
    with open(os.path.join(src, "_locales", loc, "messages.json")) as f:
        msgs = json.load(f)
    def resolve(v):
        mm = re.fullmatch(r"__MSG_(\w+)__", v) if isinstance(v, str) else None
        return msgs[mm.group(1)]["message"] if mm else v
    for k in ("name", "description", "short_name"):
        if k in m:
            m[k] = resolve(m[k])

perms = m.setdefault("permissions", [])
for p in patch.get("add_permissions", []):
    if p not in perms:
        perms.append(p)

if patch.get("background_from_service_worker"):
    with open(os.path.join(src, m["background"]["service_worker"])) as f:
        sw = f.read()
    body = re.search(r"importScripts\(([^)]*)\)", sw, re.S)
    scripts = re.findall(r'"([^"]+)"', body.group(1))
    if not scripts:
        sys.exit("no importScripts list in service-worker.js")
    for s in scripts:
        if not os.path.exists(os.path.join(src, s)):
            sys.exit("service-worker.js imports a missing file: " + s)
    m["background"] = {"scripts": scripts}

ins = patch.get("insert_content_scripts_before")
if ins:
    cs = m["content_scripts"]
    idx = next((i for i, e in enumerate(cs) if ins["script"] in e.get("js", [])), None)
    if idx is None:
        sys.exit("no content script entry with " + ins["script"])
    cs.insert(idx, ins["entry"])

for k in patch.get("remove_keys", []):
    m.pop(k, None)
for k, v in patch.get("set", {}).items():
    m[k] = v

# Insert browser_specific_settings before "storage" like the hand-written copy did: purely cosmetic.
order = list(m.keys())
if "browser_specific_settings" in order and "storage" in order:
    order.remove("browser_specific_settings")
    order.insert(order.index("storage"), "browser_specific_settings")
m = {k: m[k] for k in order}

with open(out, "w") as f:
    json.dump(m, f, indent=2, ensure_ascii=False)
    f.write("\n")
