# Focus Filter Suite: heartbeat (extension side)

FocusLock's side is built, and the Focus Filter Suite extension sends the beat from version 2.76.0 (Firefox and Edge, `mac-beat.js` and `managed-schema.json`, once a minute from an alarm plus every 30 seconds while the background is awake). The notes below describe what it does, for any other extension that wants to check in.

## manifest.json

```json
{
  "permissions": ["storage"],
  "host_permissions": ["http://127.0.0.1/*"],
  "storage": { "managed_schema": "managed-schema.json" }
}
```
(Keep your existing permissions; add these. In an MV2 manifest, put `"http://127.0.0.1/*"` in `permissions` instead of `host_permissions`.)

## managed-schema.json

```json
{
  "type": "object",
  "properties": {
    "heartbeat": {
      "type": "object",
      "properties": {
        "port": { "type": "integer" },
        "secret": { "type": "string" }
      }
    }
  }
}
```

## background.js

```js
// Heartbeat to FocusLock (only when FocusLock's policy supplies a port and secret).
async function sendBeat() {
  try {
    const managed = await browser.storage.managed.get("heartbeat");
    const hb = managed && managed.heartbeat;
    if (!hb || !hb.port || !hb.secret) return;          // not set up: send nothing
    await fetch(`http://127.0.0.1:${hb.port}/beat`, {
      method: "POST",
      headers: { "X-FocusLock-Secret": hb.secret },
      cache: "no-store",
    });
  } catch (e) {
    // FocusLock not running or no policy: nothing to do
  }
}

sendBeat();                                              // on browser / extension start
setInterval(sendBeat, 60 * 1000);                        // then once a minute
browser.runtime.onStartup.addListener(sendBeat);
```
A background page keeps the timer alive in Firefox MV2; if you use an MV3 event page, use `browser.alarms` (permission `"alarms"`) with `periodInMinutes: 1` instead of `setInterval`.

## Getting your data back after a reinstall (optional, recommended)

Removing the extension and installing it again wipes its own storage, which would put its settings back to the start. FocusLock keeps a copy so that doesn't help. The extension saves its settings with `PUT /state` whenever they change, and on start, if its own storage is empty (a fresh install), it asks for them with `GET /state` and restores them. `GET /rules` gives the current rules as a focus-rules v1 file (sites, downtime, Mac apps) if you would rather rebuild from those.

```js
async function focusLock() {
  const managed = await browser.storage.managed.get("heartbeat");
  const hb = managed && managed.heartbeat;
  if (!hb || !hb.port || !hb.secret) return null;
  const call = (method, path, body) => fetch(`http://127.0.0.1:${hb.port}${path}`, {
    method, cache: "no-store",
    headers: { "X-FocusLock-Secret": hb.secret, "Content-Type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  return { call };
}

// After every settings change (one JSON object, at most 1.5 MB):
async function saveToFocusLock(settings) { const fl = await focusLock(); if (fl) await fl.call("PUT", "/state", settings); }

// On start: a fresh install has nothing of its own, so take FocusLock's copy.
async function restoreFromFocusLock() {
  const own = await browser.storage.local.get(null);
  if (Object.keys(own).length) return;                      // not fresh
  const fl = await focusLock(); if (!fl) return;
  const reply = await fl.call("GET", "/state");
  if (reply.status === 200) await browser.storage.local.set(await reply.json());
}
```
Treat the copy as the authority on a fresh install and make loosening after that go through the extension's own delays as usual; FocusLock stores whatever the extension sends and does not judge it. The file is root-only on disk.

## How it behaves
- FocusLock puts `port` and `secret` into Firefox's policy (managed storage) for every protected extension, so nothing secret is in the store zip. The policy also force-installs the extension and allows it in private windows.
- Firefox is closed if it is running and no beat arrived for 90 s (60 s after launch). With the guard on, this applies from the very first run: until the extension is installed and beating, Firefox is closed again each time it is opened. Turn the guard off (it waits the Extensions delay) if you need Firefox without the extension.
- Beats work without the `127.0.0.1` host permission, because the listener answers the CORS preflight; MV2 manifests grant everything at install, and MV3 host permissions are only needed for the extension's own use of other sites.
- Without the policy (no FocusLock), `storage.managed` is empty and nothing is sent.

## Per-browser secrets and Chromium browsers

Each browser family gets its own secret: Firefox (Firefox, Nightly, Developer Edition), Zen, Chrome, Edge, and the other
Chromium browsers (Brave, Chromium, Vivaldi). A beat only counts for the family whose secret it carries, so a test `curl`
with Firefox's secret can never switch on Zen's guard, and Edge answering never keeps a Chrome without the extension open.
Chrome keeps the secret every Chromium browser shared before 0.4; Edge and the others get new ones (the extension reads
them from managed storage on every beat, so nothing changes on its side).

Protection > Browsers always lists Chrome, Edge and Firefox. Each counts as protected only while its extension answers
(a beat in the last 90 s), or, when it isn't open, once it is guarded (closed if opened without the extension). A browser
that is open and not protected makes the device file's `protection` `warn`.

- **Timing:** a browser running with no beat is closed about 90 s after it started. If beats stop mid-run it is closed about
  90 s after the last one (checks run every 5 s). It gets SIGTERM, then SIGKILL 3 s later.
- **Firefox** is guarded from its very first run. **Zen, Chrome, Edge and the other Chromium browsers** are each guarded
  only after that browser has sent one valid beat with its own secret (proof its policy works on this Mac). Until then it
  is left open and shown as "Not protected". Reset one by deleting `zen-learned-v2`, `chromium-learned-v1` (Chrome),
  `edge-learned-v1` or `chromium-other-learned-v1` in `/Library/Application Support/FocusLock/` and restarting the daemon.
- **Chromium:** add the 32-letter extension ID (a-p) in the extensions list; leave the address empty for the Chrome Web Store.
  FocusLock writes `ExtensionInstallForcelist`, `IncognitoModeAvailability = 1` (Edge: `InPrivateModeAvailability = 1`) and the extension's managed storage
  (`heartbeat.port`, `heartbeat.secret`) to `/Library/Managed Preferences/<browser>.plist`. The extension must read
  `chrome.storage.managed` and beat to `http://127.0.0.1:<port>/beat?s=<secret>`. Chrome often ignores force-install on a Mac
  that isn't MDM-managed; if so no beat arrives and the browser is simply left alone.

## Websites are enforced by the extension, from the app's rules

FocusLock no longer writes `/etc/hosts`. The extension should read the app's website rules with `GET /rules?s=<secret>` (the focus-rules
file: every `block` entry, plus downtime) and enforce them itself, then re-read them every minute or so. If the extension keeps its
own copy, the app's rules are the ones to trust: loosening them in the app waits the delay, and the extension must not apply a looser
version sooner. The first run of the new daemon removes the block an older version left in `/etc/hosts`.
