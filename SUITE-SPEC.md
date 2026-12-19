# Focus Filter Suite: shared spec for all three apps

Every app (extension in `extension/` + `extension-firefox/`, Mac in `FocusLock/`, Pixel in `android/`) follows this.
Change this file first if something here has to change, so the apps stay in step.

## 1. Name
- Product name everywhere users see it: **Focus Filter Suite**.
- Platform suffix only where needed: "Focus Filter Suite for Mac", "Focus Filter Suite for Android".
- Mac: change only what users see (CFBundleDisplayName/CFBundleName, menu titles, window titles, dialogs, README).
  Keep bundle IDs (`com.focuslock.*`), launchd labels, `/var/db/focuslock`, binary names and `focuslockctl`, so
  upgrades, the Accessibility permission and XPC client pinning keep working. Renaming the .app file is optional; if
  done, update install-dev.sh, uninstall, ClientRequirement.defaultClientPaths and remove the old bundle on upgrade.

## 2. Tabs and words
Five tabs, this order, these names, on every app: **Today · Rules · Protection · History · Settings**.
- Mac's separate "Sharing" section moves into Protection > Partner (and gist sync into Settings > Sync).
- Protection sub-pages, same names everywhere (leave out ones a platform can't have):
  **Checks · This device · Browsers · Partner · Making loosening harder**.
- Rule kinds, same names everywhere: **Block · Allow · Limit · Downtime · Lock · Ask why first · No loosening**.
  Android's "Commands" becomes "Rules".
- Settings sub-pages: **Look · Sync · AI · Data · Help**.
- Help text: one plain sentence, then a "More" link/disclosure for the rest. No paragraph-long help strings.

## 3. Colours (light / dark)
| role | light | dark |
|---|---|---|
| accent (selection, primary buttons) | #0062CC | #4A9CFF |
| red (blocked) | #C4231A | #FF6961 |
| orange (waiting / delay running) | #9A5200 | #FFA53D |
| green (fine / on) | #1E7A34 | #4CD471 |
| background | #F2F2F7 | #111113 |
| surface (cards) | #FFFFFF | #1F1F22 |
| line | #E3E3E8 | #35353A |
| text / muted text | #111113 / #5F5F64 | #F4F4F6 / #A4A4AB |
Use these exact values (one shared constant/theme per app), not platform system colours. Icon: white padlock on the
navy gradient #2F4680 to #1C2547.

## 4. Style settings (extension)
Keep: theme (system/light/dark), accent colour, reduced motion follows the system. Remove the rest
(density, corners, font, cards, background, size, lines, nav position); existing saved values are ignored.

## 5. Sync through the private gist (one gist, set up once per device)
Existing (keep): `rules.txt` (two-way, three-way merge, stricter wins), `focus-rules.json` (portable subset).
New files in the same gist:
- `settings.json`: `{ "format":"ffs-settings","version":1,"updatedAt":ISO,"delays":{ "<group>": minutes },
  "settings":{ ... } }`. Delays merge **stricter wins** (larger delay applies at once; a smaller one only after the
  current delay has passed, the same as any loosening). Other settings: last writer wins, except any setting that
  weakens protection, which goes through the delay like any loosening. Groups: schedules, apps, websites, extensions,
  curfew, ai, downloads, rules, protection.
- `devices/<device-id>.json`: written by every app every 5 min and on every change:
  `{ "format":"ffs-device","version":1,"id","name","kind":"mac|android|firefox|edge|chrome","app":"<name> <version>",
  "at":ISO,"locked":bool,"lockUntil":ISO|null,"reason","downtime":bool,"protection":"ok|warn|off","focusSession":ISO|null }`.
  Gists can't have folders: the file name is `device-<device-id>.json`.
- `lock.json`: "lock everywhere": `{ "format":"ffs-lock","version":1,"id":uuid,"from":device-id,"until":ISO,
  "reason" }`. Every app that sees a lock with `until` in the future that it hasn't applied starts a lock until that
  time (tightening, so at once). A lock can't be ended early through the gist; deleting the file doesn't unlock.
- All timestamps checked against each app's trusted clock, not the wall clock.
- Mac and Pixel gain gist read/write with the same token + gist id the extension uses (stored only on the device:
  Keychain on Mac, EncryptedSharedPreferences/Keystore on Android). Nothing syncs until the user sets it up.

## 6. Today tab: all devices
Top of Today shows one row per device from the `device-*.json` files: name, kind icon, locked/downtime/fine in the
colours above, "last seen" (grey and "not seen for X" after 15 min). A "Lock everywhere" button writes `lock.json`.

## 7. Same features everywhere (where the platform allows)
Streaks and focus sessions exist on Android and the extension: add them to the Mac with the same names and rules.
Grayscale and home-screen widgets stay Android-only (macOS needs Xcode-built extensions for widgets).

## 8. Look, part 2 (decided 19 Dec)
- **Accents.** Red, orange and green mean only blocked, waiting and fine; they are never accent choices.
  Accent choices on all three (light / dark): Blue #0062CC / #4A9CFF (default), Indigo #4B49C8 / #8583FF,
  Purple #8A3FC7 / #C38BFF, Teal #00788A / #3CC8D9, Graphite #4A4A50 / #B8B8BF. No custom colour.
- **Look page** (Settings > Look) is the same everywhere: Theme (System, Light, Dark), Accent, Text size
  (Pixel keeps it; Mac and extension add it: Small, Default, Large). Nothing else: no corner, compact,
  icon, tab-label, tab-order or block-style settings.
- **Sub-page switcher.** No rounded pills or segmented controls for sub-pages. Sub-pages are a row of plain
  text tabs, sentence case, the selected one in the accent with a 2 px accent underline, a 1 px line below the row.
- **Type scale** (pt on Mac, sp on Android, px in the extension): title 28 semibold, headline 17 semibold,
  body 15, caption 13, mono 13 (tabular digits for times and countdowns).
- **Radii:** cards 14, controls 10 (buttons, fields, rows), chips fully round.
- **Section headers:** sentence case, caption size, muted. Never all caps.
- **Durations:** `45 s`, `12 m`, `1 h 5 m`, `2 d 3 h` (largest two units). Times: 24-hour `21:30`.
  Each tool has one formatter with tests for these exact strings.
- **Status messages:** one bar with at most one action (Undo or Cancel): bottom of the window on Mac and
  extension, Snackbar position on Android. No other toasts or notice bars.
- **Waiting rows:** "Applies in 12 m" (orange), "Waiting for partner", and a Cancel button. Same words everywhere.
- **Empty states:** one sentence plus one button that opens the matching editor (e.g. "No rules yet." + "Add rule").
  No starter templates and no session presets.
- **Help text:** one sentence (≤140 characters) plus "More"; each tool has a test that fails on longer help without More.
- **Today hero:** one card at the top: status word in its colour (Free / Locked / Waiting), time left, and one
  primary button (Start focus when free, Lock everywhere otherwise). Pixel may draw time left as its ring.
- **Status at a glance:** three states, the same everywhere: free (muted), locked (red), waiting (orange). Used by
  the Mac menu-bar icon, the extension toolbar badge and the Pixel quick tile and widget.
- **Block screen:** suite dark background #111113 (pure black optional, under Look). Centred: app or site icon,
  headline "X is blocked", the reason in body muted, time left in title size with tabular digits, then buttons
  Go back (primary) and Why (secondary), and one quiet link "Ask for more time" (a loosening request that waits
  the delay as usual). Same on all three.
- **Extension popup** loads `ui-family.css` and the saved theme, accent and text size; no colour copy of its own.

## 9. Behaviour, part 2
- **One rule language.** The Pixel grammar (`android/.../core/RuleManual.kt`) is the reference. Every tool
  accepts every line in it: what a platform can't do is kept and shown as "not on this device", never refused,
  so a rules file synced from another device always loads. Shared cases live in `suite-tests/rules/*.json`
  (format: `[{"line": "...", "ok": true, "means": "short plain description"}]`); every tool's test suite runs
  every file in that folder.
- **Sessions everywhere.** `lock.json` gains an optional `session`: `{"name": "Deep work", "minutes": 50,
  "strict": true}`. A device that knows a session of that name starts it; one that doesn't applies a lock with
  that name as the reason. Same tightening-only rules as a lock.
- **Pixel syncs both ways** like the extension: `rules.txt` (three-way merge, stricter wins) and `settings.json`.
- **Weekly report.** Each `device-<id>.json` gains `days`: the last 7 days as
  `{"2026-12-19": {"focusMinutes": 50, "blocked": 12, "limitedMinutes": 34}}`. History has a "This week, all
  devices" card that adds them up, with per-device rows below.

## 10. Part 3 (decided 19 Dec): the plan's Next and Later items
- **Durations round up** everywhere: a part minute counts as a whole one (12 m 5 s → `13 m`); under a minute shows seconds.
- **Rules from other devices always load:** a `define` a tool can't evaluate is kept as "not on this device", and
  `when` lines that use it are kept the same way (never refused).
- **Icons:** `design/icons/*.svg` is the one source. Mac and extension draw tabs, rule kinds and device kinds
  from it (Mac: converted to template PDFs or paths; extension: inline from the same SVGs).
- **Browsers checked:** the Mac checks Chrome, Edge and Firefox (extension installed and answering). The Pixel
  checks Firefox and Edge; Chrome on Android is not a protected browser (it can't run the extension).
  Chrome Web Store gets its own zip from the same source.
- **Breaks in sessions:** `session NAME DUR [strict] break B every E` works the same on all three (Pixel is the
  reference). During a break the session's blocks pause; strict sessions still refuse loosening.
- **Warnings:** before a lock, limit, downtime or session starts or ends: at 10 m and 1 m, worded
  "Locks in 10 m", "Downtime in 1 m", "Limit for reddit.com reached in 1 m". Same timing and words everywhere.
- **Guided setup:** the same five steps everywhere: Name this device, Protection checks, Sync (optional), First rule,
  Partner (optional). Each device's protection health (from its device file) shows on Today.
- **Partner approves from any device:** a waiting change that needs the partner is written to the gist as
  `requests.json` (`[{"id","from","change","at"}]`). A partner code typed on any of the user's devices that is valid
  there approves it; the approval is written to `approvals.json` (`{"id","by","at","step"}`) and each device accepts
  it only if the code's time step wasn't used before and the request exists. Codes are never written in clear.
- **Calendar sessions:** `session NAME when calendar "Study"` starts the session while a matching event runs
  (Pixel already reads calendars; Mac uses EventKit and asks for access). Ending the event early still ends the session.
- **Clean-day calendar** in History: a month grid, clean days in green, others muted, today outlined.
- **Accessibility:** every control labelled for VoiceOver/TalkBack/screen readers, text size honoured, reduced
  motion respected, muted text ≥ 4.5:1 on cards in both themes.
- **Shortcuts:** extension keyboard shortcut to start the last session and to open Today; Mac URL scheme
  `focusfiltersuite://session?name=…` plus menu items with keyboard shortcuts (App Intents need Xcode: not now);
  Pixel quick tile long-press opens Today, and a second tile starts the last session.
- **Other languages:** Pixel guards match Settings pages by resource/view ID or intent, never by English text
  (this is also a bypass). All user-facing strings move to resources ready for translation.
