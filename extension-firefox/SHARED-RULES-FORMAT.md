# focus-rules v1: one rule file for the extension, the Mac app and the Pixel app

A plain JSON file. The extension writes it (Settings > Global > "Download focus-rules.json", and automatically as
`focus-rules.json` inside your private gist whenever gist sync runs). The Mac and Android apps can read it, and may
add their own entries under `apps`.

```json
{
  "format": "focus-rules",
  "version": 1,
  "generatedAt": "2026-12-15T13:30:00.000Z",
  "generatedBy": "focus-filter-suite 2.55.0",
  "block":    [ { "site": "reddit.com" }, { "site": "instagram.com", "path": "/reels" } ],
  "limit":    [ { "site": "youtube.com", "minutes": 60, "per": "day" } ],
  "downtime": [ { "from": "23:00", "to": "07:00" } ],
  "apps": {
    "android": [ { "package": "com.instagram.android", "action": "block" } ],
    "mac":     [ { "bundleId": "com.apple.Safari", "action": "block" } ]
  },
  "skipped": 3
}
```

## Fields
- `format` must be `"focus-rules"`; `version` is an integer. Readers must refuse a higher version than they know.
- `block[]`: `site` is a bare host name (no scheme, no `www.`; subdomains are included). Optional `path` is a prefix
  starting with `/`, compared lower-case after decoding `%xx`, collapsing `//` and resolving `.`/`..`.
- `limit[]`: `site` (and optional `path`), `minutes` (> 0), `per` is `"day"` or `"week"`.
  When two limits cover the same address, the stricter one applies.
- `downtime[]`: `from`/`to` as `HH:MM` (24 h); a window with `from` later than `to` crosses midnight.
- `apps`: free space for each app's own entries, keyed by platform. The extension ignores it (and counts it as
  "skipped" on import), and a program that rewrites the file must keep other programs' entries.
- `skipped`: how many extension rules could not be expressed in this file (AI checks, friction, conditions, ...).
  They still apply inside the extension.

## Rules for programs that read it
1. Treat the file as untrusted input: validate every entry, ignore what you don't understand.
2. Never loosen on the strength of the file alone. Removing a block or raising a limit should wait out the same
   delay the app uses for its own changes (the extension does this too).
3. Read-only is fine. Only write back if you merge, keep `apps` entries of other programs, and bump `generatedAt`.

# The other files in the sync gist (SUITE-SPEC.md §5-6)

The gist that holds `rules.txt` and `focus-rules.json` also holds these. The token and gist id stay on each device.

- `settings.json` (`"format":"ffs-settings"`): `delays` in minutes per group, `settings` by name. The extension has one
  delay for its written rules and stands for the groups `rules` and `websites` with it; other groups are kept as they
  are. Delays merge three-way, stricter wins: a longer delay applies at once, a shorter one is queued behind the
  current delay. Settings the extension shares: `theme`, `accent`, `toolbar`, `quickActions` (last writer wins),
  `notify` (switching messages off or sending them elsewhere waits out the delay) and `partner` (another device can
  switch the partner lock on, never off or to a different code). A new device takes the gist's values instead of
  overwriting them. Not shared: the GitHub token, the gist id, the Anthropic key, the AI setup, the Pixel token.
- `device-<id>.json` (`"format":"ffs-device"`): written every 5 minutes and on every change. Today shows one row per
  device; a device not seen for 15 minutes turns grey.
- `lock.json` (`"format":"ffs-lock"`): "Lock everywhere". A lock this device hasn't applied, with `until` in the
  future, starts at once (at most 7 days ahead). It can't be ended early: a shorter lock, a deleted file or a deleted
  local record changes nothing, and while it runs no loosening can be started.

# Limits: ways round the extension that it can't close by itself

The extension closes what it can (see below); these remain, and the Mac and Pixel apps cover some of them.

- **Removing or switching off the extension.** A browser lets you do it. On a Mac, the Focus Filter Suite app closes
  the browser when the extension stops checking in (Protection > This device); on Android, the Pixel app blocks the
  browser. Elsewhere nothing stops it.
- **Private windows** are only covered when the extension is allowed there. The badge, Today and Protection >
  Browsers warn when it isn't; the browser doesn't let an extension switch this on itself.
- **Other browsers, and browser pages** (`about:`, `chrome://`, `edge://`, the new-tab page, the extension store,
  `view-source:`, PDF viewers, `data:`/`blob:` pages) can't run the extension. Install it in each browser you use and
  let the Mac or Pixel app block the rest.
- **Alternative front ends and mirrors** (Invidious, Nitter-style sites, unknown proxies) are other sites: block them
  by name. Archive, cache, translate, AMP and reader services are unwrapped and count as the site they show.
- **Developer tools on the settings page** can write browser storage. The background now undoes any change to the
  written rules or their delay that skipped its wait, but other stored state (today's usage, strikes, a focus session,
  the partner-lock flag, the pairing tokens) can still be edited there.
- **The partner lock** is checked inside the browser, so someone with developer tools could mark a waiting change as
  approved. It raises the effort, it isn't a safe.
- **Time limits across devices** add up only between browsers that share browser sync (`chrome.storage.sync`);
  usage isn't sent through the gist.
- **The clock**: the extension corrects for a changed computer clock (`clock.js`), but while offline after a restart
  it can only use the last correction it saved.

Closed in 2.80.0: the developer-console switch that turned all delays off; loosening written straight into storage;
focus-session checks that let a page through when they failed or timed out; strikes counted for blocked embeds; a
lock that could be ended by deleting its record; Google cache addresses (unwrapped like the other proxies).
