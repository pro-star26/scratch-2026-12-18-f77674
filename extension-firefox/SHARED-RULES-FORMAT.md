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
