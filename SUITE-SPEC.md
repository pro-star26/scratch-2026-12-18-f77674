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
