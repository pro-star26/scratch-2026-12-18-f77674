# Focus Filter Suite for Android

Blocks sections of Instagram and Snapchat (Reels, Explore, Stories, Spotlight, or the whole app) and
enforces downtime for all apps, using an Accessibility Service. Same rule as the browser extension:
**tightening is instant, loosening waits for a per-group delay.**

## Build
- Android Studio: open this folder, Run. Or
- GitHub: push this folder to a repo; the Action in `.github/workflows/build.yml` runs the core tests and
  builds `app-debug.apk` (download it from the run's artifacts).

## Signing keys
The keystores and their passwords are not in git. Put `focusfilter.keystore` (CI debug key) and `upload.keystore`
(Play upload key) in `app/`, and their passwords in `keystore.properties` next to this README, or set the same names as
environment variables / CI secrets: `FOCUSFILTER_DEBUG_STORE_PASSWORD`, `FOCUSFILTER_DEBUG_KEY_PASSWORD`,
`FOCUSFILTER_UPLOAD_STORE_PASSWORD`, `FOCUSFILTER_UPLOAD_KEY_PASSWORD`. Without them, debug builds use Android's own
debug key and release builds come out unsigned.

## Install / set up
1. Install the APK (allow "install unknown apps").
2. Android 13+: Settings → Apps → Focus Filter Suite → ⋮ → **Allow restricted settings**.
3. Settings → Accessibility → Focus Filter Suite → turn on.
4. In the app: **Activate device admin** (blocks uninstall), allow notifications, turn **Protection** on.
5. Set delays (minutes) per group *before* you need them — a delay of 0 means loosening is instant.

## Tuning the Instagram/Snapchat rules
The element IDs in `core/Rules.kt` (`DefaultRules`) are best guesses and WILL need adjusting.
In the app: **Capture next screen (8s)**, switch to the app and open the screen to block (e.g. Reels),
then **Share last dump** and send it. Check the dump for personal text first.

## Protection (Layer 1)
- While Protection is on, this app's Settings pages, installers, and the "Set time automatically" page are bounced.
- Request unlock opens a 10-minute window, after the Protection delay.
- Device admin blocks uninstall; a 15-minute alarm notifies if the accessibility service gets turned off.

## Tests
The rule engine and everything else in `core/` is plain Kotlin, tested by `tests/CoreTests.kt` (a `main` that prints
PASS/FAIL and exits non-zero on a failure). Compile `app/src/main/kotlin/app/focusfilter/core` and `tests` together for
the JVM and run `CoreTestsKt`, for example with a small Gradle project using `kotlin("jvm")` and `application`.

## Sync with the other apps (SUITE-SPEC §5-6)
Settings > Sync takes the same GitHub token (gist permission only) and gist id as the browser extension. They are
encrypted with an AES key that lives in the Android Keystore; only the ciphertext is stored. Nothing syncs until both are set.
- Reads `focus-rules.json` (through the existing shared-rules path), `settings.json` (delays only, stricter wins: a
  longer delay applies at once, a shorter one waits out the current delay) and `lock.json`.
- Writes `device-<id>.json` every 5 minutes (from the service loops and the watchdog) and a few seconds after any change.
- Today shows every device and a **Lock everywhere** button that writes `lock.json`. On this phone a lock is a downtime
  until its end (renewed 24 hours at a time) plus a strict lock, so nothing can be loosened before it ends. Deleting
  `lock.json` changes nothing.
- This phone doesn't write `rules.txt` or `settings.json` (its rule language and settings differ); the `settings` part
  of `settings.json` isn't read, as none of its keys exist here yet. Suite groups with nothing like them here
  (websites, extensions, downloads) are ignored.
- Not tested against GitHub from a phone here (no device or emulator was available).

## Limits (bypass audit, 2026-12)
Fixed in this pass: see the commit "close bypasses found in the audit". What is still possible without waiting:
- **Safe mode** from the hardware keys at boot, **factory reset** from recovery, and **ADB** with debugging already on.
  Device owner mode stops safe mode, factory reset and debugging; without it the app can only warn.
- **Force stop** by ADB or an OEM "cleaner" that doesn't go through Settings. Android then also clears the watchdog's
  alarms, so nothing restarts until the app is opened. Device owner mode refuses Force stop for this app.
- **Another language**: the guard recognises Settings pages by English words. With the phone in another language the
  protected pages (app info, Developer options, Date & time, Users) aren't recognised.
- **Clock**: on Android 12 and older (no network time API) a clock set by hand is believed while automatic time is on,
  and a jump across a restart can't be told from a long power-off. A changed **time zone** moves every downtime window;
  the Date & time pages are guarded, and device owner mode keeps the zone automatic.
- **Users and profiles**: the Users page is guarded, but the user switcher inside the quick-settings shade isn't, and
  users or profiles that already exist aren't removed. Device owner mode refuses new users, switching users and work,
  clone or private profiles.
- **Quick-settings tiles** (wireless debugging and other developer tiles) live in the shade, which is never blocked.
- **The browser extension link**: the pairing token is shown in the app, so anyone holding the phone can fake the
  extension's heartbeat from a terminal app and get round `require extension`. Another app that takes the server's port
  first would receive the token; anything sent to `/rules` still only loosens after the delay.
- **Shared rules and the gist**: anyone with the gist token can publish looser rules or shorter delays. They still wait
  for this phone's delays (and need the friend code when one is set).
- **Place conditions**: a Wi-Fi name isn't authenticated and a mock-location app can fake the position.
- Instagram/Snapchat updates can break section rules.

## Written rules (0.23.0)

A port of the Firefox extension's 2.31 rules: one rule per line (`block instagram/reels when weekdays`, `limit snapchat 1h`, `check gambling`, `allow <package> when downtime`, `define work = 09:00-17:00 weekdays`). Rules sit on top of the switches and never turn one off. Tightening is instant; loosening waits for the delay. The in-app Manual (Written rules) lists everything; `core/RuleManual.kt` is that text and its example lines are tested.
`check` uses the AI review key to tag installed apps with your categories (`AppReviewer.tagAsync`).
Not ported: website rules (the phone version can't see browser addresses) and per-site delay-reduction percentages.

## Commands (0.26.0)

One command per line in the Commands section. A quoted word is an AI category, so `block "games" when sat 15:00-16:00`, `block "games" when usage "games" over 1h` and `limit "games" 90m` work. Put `#` in front of a line to pause it. See the in-app Manual (`core/RuleManual.kt`; its example lines are tested).

## 0.27.0

Status shows the service's last check and any problem it hit; a failing side job (screen dimming, music control, commands) can no longer stop blocking. A `downtime` command now pauses apps that are not on the allowed list. Instagram, Snapchat and Blocking schedules screens removed (use commands). Find an app (search by name, package or AI category), Insert an app and Find in the commands box. Test the AI connection.

## 0.28.0
- "Why was this blocked?" log (last 50 blocks, Status section).
- `per week` allowances: `limit "games" 5h per week`, `usage X over 5h per week` (rolling 7 days).
- Risky-edit warning before saving commands.
- Correctable category tags (Find an app > Categories), delayed like other loosening, included in settings export/import.
- Calmer AI checks: 30s debounce, growing backoff, 30 automatic calls/day, only new categories asked about.

## 0.28.1
- Blocked apps playing in a picture-in-picture window (e.g. YouTube Shorts after pressing Home) are now found, paused and brought back to be blocked.

## 0.28.2
- "AI usage" row: calls and tokens this month, from what the provider reports.

## 0.29.0
- Review rules text applies at once. Blocks from a review land instantly; approving an app the review had blocked, or a new app within the AI delay of a rules edit, waits for the AI delay.
- Removed the AI usage row.

## 0.29.1
- Find an app > app now shows why it is or is not blocked right now (reviewable, switches, lists, service heartbeat).
- A failed "can this app be reviewed" lookup is no longer remembered as "no".

## 0.29.2
- Fix build error in AppReviewer (package name shadowed by a local variable).

## 0.30.0
- Morning fix: the watchdog restarts the accessibility service if Android left it enabled but not running (needs the WRITE_SECURE_SETTINGS grant); a lost check timer no longer stops checks; receivers and events are crash-guarded; the 15-minute alarm now wakes the phone.
- Commands split into "raw edit" and "your rules" (one row per command: pause, bring back, edit, remove) plus "Command settings".

## 0.30.1
- Downtime brightness goes to 20 0nstead of zero.

## 0.31.0
- "Close blocked apps" switch (Music and video section): a blocked app is sent Home and its background process is stopped (needs the normal KILL_BACKGROUND_PROCESSES permission). Also tried on picture-in-picture windows.

## 0.32.0
- Daily limits section removed (commands cover it); older limits show under "Older switches still on"; Status shows time left for command limits too.
- Blocked/approved lists are sub-sections of App review (AI); Protection health is a sub-section of Protection.

## 0.33.0
- Status: "Run self-test" (service, permissions, battery, rule engine, block screen) and "Weekly summary" (blocks per day, top apps and reasons, time in limited apps).

## 0.34.0 - Firefox guard
- Switch "Block Firefox without the extension" (Firefox guard section). Firefox shows a block screen unless the Focus Filter Suite extension has sent a heartbeat in the last 3 minutes and reports it is allowed in private windows.
- Heartbeat contract: `POST http://127.0.0.1:47831/heartbeat` with `{"token","version","privateAllowed","ts"}`; 200 `{"ok":true,"xpiVersion":"..."}`, 403 for a wrong token. `GET /focus-filter-suite.xpi` serves the bundled file (`app/src/main/assets/focus-filter-suite.xpi`, which you add yourself: it must be the signed file, this repo does not contain it).
- Token: Firefox guard > Token > Show and copy; paste it into the extension settings (Global tab).
- Block screen buttons: Install / reinstall extension, Open add-on settings (each gives 10 minutes, 3 times a day), Go to home screen.
- Foreground detection uses the existing accessibility service (not UsageStats).

## 0.34.1
- Fix build error: two variables named dc in the settings screen.

## 0.35.0
- Removed "Close blocked apps" (Home + stop the app). The block screen now stays up and you leave with its button. A saved "on" for that switch is ignored; KILL_BACKGROUND_PROCESSES permission removed.
- Picture-in-picture: a blocked app in a small window is paused and brought back to full screen so the block screen covers it. It is no longer stopped with a process kill. Checked on every window change, not just on the timer. Not run on a device by me; the build is checked by CI.
- Block screen asks "Why did you open this?" (Bored / Habit / Stressed / Need it for something / Just checking). Tapping one only records it (counted per day, shown in Weekly summary); it never unblocks anything. Not shown on the Firefox set-up screen.

## 0.36.0
- Block screen: the reason sits in a box headed "Why this is blocked".
- New command `intent APP-or-"category" [when …]`: opening the app asks "What are you here for?" (Message someone / Look something up / A specific task / Just a short break) and how long (5/10/15/30 min). Start opens a timed session; when it ends the prompt returns ("Your time in X is up"). Your answers are counted in Weekly summary. Adding the line is instant, removing it waits. Media from an app under an intent rule isn't stopped during its session.
- New command `protect APP`: the uninstall dialog, App info page and Play Store page for that app are locked while the line exists (matched by the app's name next to "Uninstall"/"Deactivate"). Removing the line waits for the Protection delay. Cannot be done for apps the phone's own system screens don't name; uses the accessibility service, not device-owner rights.
- Commands: "Check my commands" lists clashes (an allow that a same-scope block always beats, a limit or intent under an always-on block, repeats) plus risks. New clashes in lines being saved are shown in the save confirmation.
- Not built: cross-device limits (needs a server or account; this app has none).
- Tests: 755 pass. The Android side is checked only by CI.

## 0.37.0
- Sections: every section can be folded on its own. "Commands" (raw edit, your rules, Command settings) and "Downtime and sleep" (Downtime, Allowed during scheduled downtime, Start downtime now, Screen during downtime) are now one dropdown each, with the same sections folded individually inside.
- "Arrange sections" (top of the screen): up/down to reorder, and a move button to put any section into another section or back to the top (one level of nesting). "Reset" restores the default layout. "Collapse all" / "Expand all" next to it. Arrows, not drag and drop: no extra libraries and nothing to get stuck.
- Removed: the Firefox guard (and its local server and settings), Delay reductions (lowering a delay now always waits exactly that delay; an old saved percentage is ignored), and the old "Close blocked apps" switch.
- Block screen: when you leave with "Go to home screen", the blocked app's background process is stopped (twice, 0.6 s and 2.5 s later). It never closes an app under you and never reopens one. Android can't stop an app that is playing through its own foreground service, so "Music and video" (pause) is kept for that. KILL_BACKGROUND_PROCESSES permission is back for this.
- Tests: 718 pass (old saves with removed features still load). The Android side is checked only by CI.

## 0.38.0
- Share sheet and other helper screens (share sheet, file picker, permission and Google sign-in sheets) follow the allowed app that opened them, for 3 minutes, so sharing a link from an allowed browser works in downtime. If that app wasn't allowed they are blocked like any app. Any other package can be let through with an `allow` command (the block screen names the package).
- Options with delays (new `Options`): Downtime brightness (default 20%), Bedtime wind-down (minutes before a scheduled downtime, brightness, extra dim, black and white; 0 minutes = off) and Cool-off before loosening (seconds; 0 = off). Stricter values apply at once, looser values wait for the scheduled-downtime delay (cool-off: the Protection delay).
- Cool-off: with a cool-off set, a loosening change (including a commands edit that loosens) shows what it does, makes you wait the seconds, then asks for confirmation. It still waits for its own delay afterwards.
- Status: "Every app: why it is open or blocked" lists every app with the reason. Warnings appear there and in the weekly summary when an Instagram / Snapchat block has caught nothing in about 3 hours of use (and says if the app was updated since).
- App review: the AI can mark an answer as not confident; the reason then says "(the AI wasn't sure)".
- Weekly summary: block-free days in a row, best streak, this week vs last, walk-aways from the block screen, and up to four suggestions (wind-down, a downtime window, advice on "Bored"/"Habit" answers, a dominating app), each with a one-tap button where it is a setting or a command. Data for the hour pattern starts counting with this version.
- Not done: improving the Instagram / Snapchat matching itself (needs captures of those screens from your current app versions), and stopping apps that play through their own foreground service (needs Shizuku/ADB or device-owner rights).
- Tests: 750 pass. The Android side is checked only by CI.

## 0.40.0
- Removed the optional Shizuku mode added in 0.39.0 (the library, the manifest entries, the "Stop blocked apps" switch and its section). It needed Shizuku restarted after every phone restart, left apps suspended if Shizuku stopped, and was never run by me. If you had turned it on and apps are still "paused", they stay paused until put back with `adb shell pm unsuspend --user 0 PACKAGE` (or from Shizuku).
- Blocking stays as before: the block screen, the process stop when you leave with its button, and the music and video pause.
- Tests: 750 pass.

## 0.41.0
- **Trial**: end a line with `trial 7d` (or 2h, 1d12h, up to a year). Saving rewrites it to `trial until 2026-12-21T17:46` (your local time), counted from the moment you save. At that time the rule switches itself off and the line is deleted; that was chosen when you added it, so it doesn't wait for a delay. Taking a trial rule away early is a normal loosening and waits. `trial` and `delay` can sit in either order at the end.
- **until vs trial**: `until` is the saved, fixed end time; `trial 7d` is the length you type, turned into an `until` on save.
- **Groups**: in the commands editor write `group exams when weekdays 09:00-17:00:` and indent the lines under it (`group lab:` with no `when` just names a set). On save every line gets the group's condition added (combined with its own `when`) and a `# [exams: ...]` tag, so each is an ordinary line with its own delay; the editor folds them back under the header when you open it. `define`, `protect` and `downtime` lines can only go in a group with no condition.
- **Which AI**: Settings > AI model and key. The same choices as the Firefox extension: Anthropic; local model first, Anthropic only when it is unsure; or a model on this phone, Anthropic only if it is off. Local address and model default to `http://127.0.0.1:11434/v1/chat/completions` and `llama3.2:3b`; only this phone's own address is allowed. The handover needs an API key. Anthropic model: Sonnet or Haiku. Asking Anthropic less, using Haiku instead of Sonnet, or changing the address while a local model is asked waits for the delay. Not tested against a real server here.
- **Trusted clock**: delays, downtime windows, allowances and trials now run on a clock derived from the monotonic clock. If the date or time is changed by hand (automatic time off), the change is ignored and Status says so. With automatic time on, the network's time is believed. Limits: after a restart the monotonic clock starts again, so the time can't go back past the last time seen, but a jump forward across a restart can't be detected. This replaces the old shift-the-pending-times guard.
- **Rolling backups**: every save carries a checksum and a snapshot is kept every 30 minutes (8 kept). If the saved settings fail the checksum, or are missing, the newest good snapshot is used instead of falling back to a blank slate. There is deliberately no manual restore button (it would be a way round the delays). Backups live in the app's own storage, so clearing app data removes them too; Protection already blocks the App info page.

## 0.42.0
- **Strikes**: `strikes APP-or-"category" over N [per week]` is a condition, e.g. `block instagram when strikes instagram over 5` locks Instagram once the block screen has come up for it more than 5 times today. A strike is one block-screen episode (the same block within 90 seconds counts once). Categories count every app the AI check put in them. Counted in the usage store, so day/week rollover works like time allowances. Sections aren't supported.
- **Preview before saving**: when you save lines that name a category the AI hasn't sorted your apps into yet, you are offered "Preview": it asks the AI (one request per batch of apps; uses the local model if set), lists the apps that would be caught, and stores nothing. Then Save the lines or go back. "Save without preview" skips it.
- **Device owner mode** (Protection → Device owner). Not tested on a real phone. Set up from a computer: `adb shell dpm set-device-owner <this app>/<AdminReceiver>` (the exact command is shown in the app and can be copied); Android normally requires no accounts on the phone at that moment. Once the app is the device owner:
  - Switch "Device owner lock" (rides the Protection delay): Android refuses safe mode, factory reset, USB debugging, changing date/time (automatic time is forced on), Force stop / Clear data, adding users and unknown-source installs; apps named by `protect` lines can't be uninstalled.
  - Switch "Suspend blocked apps": any ordinary app whose verdict is a hard block is suspended by Android, checked every 30 seconds and when you open the app. Suspended apps can't start, so there is no block screen for them (Android shows its own "app paused" box). System and essential apps are never suspended.
  - Turning either switch off waits for the delay. "Give up device owner" only works once both are off, lifts everything and hands the device back (the way out, since factory reset is refused while the lock is on).
  - Only one app can be device owner, so this can't be used with Andoff. With the lock on, USB debugging is refused: finish adb work first.

## 0.43.0
- **Priority**: end a block/allow line with `priority N` (-99 to 99, default 0), in any order with `delay` and `trial`, e.g. `allow "Subway Surfers" when weekends priority 10`. When rules clash the higher priority wins first; at equal priority the more specific target wins, and block beats allow on a tie (as before). `unblock`/`unallow` still cancel by specificity. "Check my commands" no longer says an allow "never wins" when it outranks the block. Changing a line's priority is an edit of that line, so it follows the normal delay rules for adding/removing block and allow lines. Works inside groups.

## 0.43.1
- Arrange sections: the ⇄ button now shows on every section, including ones that hold others (Protection, App review). Moving one takes its sub-sections along, so Protection (with Device owner and Protection health) can go into Status, or any section into any other. Still one level of nesting.

## 0.44.0
- **Status is a dashboard**: a headline ("Everything is being enforced" or "2 things need attention"), the downtime state, block-free days in a row and how many changes are waiting, then each problem as its own tappable line (service off, protection off, USB debugging, clock changed by hand, rule-health warnings, service problems), then quick buttons (Why was this blocked, Weekly summary, Every app, Self-test, Search). The plain status rows follow underneath.
- **Search**: "Search" in the top row or on the dashboard. It looks through the text of every section and row on screen (including collapsed ones), opens the section and scrolls to it.
- **Commands editor**: colours (block red, allow green, other actions blue, keywords orange, quoted names green, numbers and times blue, comments grey), lines that don't parse are shaded red and listed as "Line N: …" under the box, and a scrolling row of chips inserts actions, clauses (when, delay, trial, priority, strikes, per week), a group block, or any example from the manual. Lines inside a group are checked when you save.
- **Downtime brightness (and the other options)**: a change that waits for the delay now shows next to the current value, e.g. "20% → 40% in 5h 12m", in orange. Raising brightness is a loosening, so it waits; lowering it applies at once.

## 0.44.1
- **Pausing a command no longer leaves a stray `# line` behind when you cancel the wait.** Putting `#` in front of a rule used to do two things: add the `# …` comment at once, and queue the removal of the real rule. Cancelling the queued removal kept the rule and left the comment too. Now the editor sends one "Pause rule" change (waits like a removal, shown as "Pause rule: …" under Waiting to apply). Cancelling it changes nothing; when it applies, the line becomes `# …` in the same place. Comments already left behind by earlier versions are ordinary lines; delete them by hand.

## 0.45.0
- **Wi-Fi and location conditions**: `when wifi "Library"` (exact network name) and `when near 51.5007,-0.1246 200m` (latitude,longitude, then 50m to 50km). `define home = wifi "Home"` then `when not home` works like any other condition. Needs location permission, and "Allow all the time" for the service to see it in the background (the Status dashboard shows what's missing and takes you to it). With no known Wi-Fi or a position older than 45 minutes the condition is false. Limits: a Wi-Fi name isn't authenticated (anyone can host a hotspot with the same name), a mock-location app can fake the position, and switching location off makes place conditions stop matching (the dashboard says so). Not tested on a phone. Google Play asks for a declaration to ship background location.
- **Focus sessions** (all commands): `session deep 50m block "social media" "games"` declares one; `session study 45m only com.android.calculator2 strict` blocks everything except the listed apps; `strict` means it can't be ended early. Lines can depend on it: `block "social media" when focus` (any session) or `when focus deep`. Start one from Commands ("Start focus session: deep") or the Status dashboard; starting is instant. Ending a non-strict session early is a loosening and waits for the commands delay. The session's length counts from the start. Sessions can't have `when`.
- **Pause before opening**: `pause instagram 10s` shows a countdown screen before the app opens; Continue works at zero and the app then stays open 10 minutes (`pause instagram 10s for 15m`). Works on apps and categories, with `when`. The pause doesn't count as a strike. Adding a pause is a tightening; removing it waits.

## 0.45.1
- "Why was this blocked?" now names the actual cause for every kind of block. Section blocks (Reels, Shorts, Spotlight …) used to say only "Blocked by Focus Filter Suite"; they now show the command line that blocked them, the blocking schedule, or the switch you turned on. Downtime lists the schedule, "Start downtime now" or `downtime` command (and any focus session) behind it. Blocking schedules and "block the whole app" say which. Entries logged before this update keep their old wording.

## 0.46.0
- **`open instagram messages`** is now a command (optionally `when weekdays`), replacing the "Instagram opens on the Messages tab" switch that took up space. If that switch was on, it is turned into the line `open instagram messages` the first time the app loads. Adding the line is instant; removing it waits for the Instagram delay.

## 0.47.0
- **The loosening lock is a command**: `lock 22:00-07:00` (nothing that loosens can be started in those hours) or `lock 22:00-07:00 pause` (waiting timers also stop counting overnight). One `lock` line at a time. The old "Loosening lock" section is gone; saved lock settings are converted into the line when the app loads. Adding it is instant. Removing it waits for the Protection delay and, unlike before, can't even be requested inside the lock hours. The cool-off option moved to the Commands section.
- **One delay for commands and limits**: "Delay for raising or removing limits" is gone; limits wait for the commands delay. If the old limits delay was longer, it is kept as the commands delay, so nothing gets easier.

## 0.47.1
- Hardening pass over the delay engine, rule language, focus sessions, place conditions and the clock. Several ways round the commitments were found and closed; the details are deliberately not written down here. New tests cover each one (core suite: 965 passing). Visible changes: a strict focus session now also locks loosening until it ends, a `wifi`/`near` change loosens only after it has held for the commands delay, and the Watchdog now keeps the service alive when you only use commands.

## 0.47.2
- Second hardening pass. A split-screen app that is blocked is now brought to the front after two seconds so the block screen shows. Only the launcher you are using and keyboards that came with the phone (or the one you picked) are exempt from blocking. A block's own delay can't be shorter than its section's. A session's blocks wait as long as the things they block. After a restart with automatic time off, a clock that jumped forward is held back until the network confirms it. Not tested on a phone.

## 0.48.0

- **First-run setup and starter templates.** The first time the app opens with nothing set up it offers ready-made command sets (quiet nights, no endless scrolling, deep work, morning focus, driving, phone down at night, think first). The same list is under Commands → Starter templates. Anyone who already has commands is left alone.
- **Recurring sessions.** `session morning 90m start 09:00 weekdays block …` starts itself (days: `weekdays`, `weekends`, `daily` or `mon,wed,fri`). Ending it early doesn't restart it the same day. A notification says when one has started.
- **Break in a strict session.** `session deep 50m strict break 5m …`: one break per session per day (up to 15 minutes). The blocks lift for the break; the strict lock on loosening stays on throughout.
- **Friend-code lock.** Status → Friend code. A friend holds a key in any authenticator app; with it on, anything that loosens (and the break) needs a fresh 6-digit code from them as well as the usual delay. Five wrong codes lock tries for 30 minutes. Tightening never asks. Send the key straight to your friend and don't add it to your own authenticator: the phone can't stop you doing that.
- **Mute during sessions.** `mute com.instagram.android when focus` (any app or category, any condition). Needs notification access. Matching notifications are snoozed for 15 minutes; calls, alarms, navigation, media controls, progress and ongoing notifications are never touched, and notification text is never read.
- **Quick Settings tile and home widget.** Both start the first session you have written and show the running one. Neither can end a session.
- **More conditions.** `charging`, `driving` (car mode, or a paired car kit / hands-free device connected), `calendar` or `calendar "word"` (an event is on now), `bluetooth "name"` (a connected audio device). Like Wi-Fi and location, a change that would loosen only counts after it has held for the commands delay.
- **Streaks and a weekly report.** Status shows days without loosening; a Sunday-evening notification summarises the week.
- **Reliability dashboard.** Status → Reliability lists what is and isn't working (service, overlay, battery, heartbeat, permissions the commands need, crashes, clock, device owner, backup), worst first.

Android parts (everything under `mobile/`, the manifest, the tile and widget) were written without a compiler or a phone; the Kotlin core is covered by the test suite.

## 0.48.1

- **Shared focus-rules v1 file.** Advanced → *Import focus-rules.json* (file picker), *focus-rules gist link* (paste a raw gist link once; it is re-read about every six hours and on demand), and *Export focus-rules.json*.
  - Reading validates every entry and ignores what it doesn't understand (the preview lists what was skipped and why). A newer `version` is refused.
  - This app has no browser blocking, so a `block`/`limit` site becomes a rule only where it is a known app's website (instagram.com, reddit.com, youtube.com, tiktok.com, x.com / twitter.com, facebook.com, snapchat.com, netflix.com, twitch.tv, pinterest.com, linkedin.com, discord.com), and `/reels`, `/explore`, `/stories`, `/spotlight` paths on the first two map to those sections. Other sites are skipped. `downtime` windows become `downtime HH:MM-HH:MM daily`; `apps.android` entries become `block <package>` / `limit <package> …`.
  - Nothing loosens from a file: new lines apply at once; a line an earlier import added and the file no longer has is removed through the normal delay (the friend code and loosening lock apply too). Lines you wrote yourself are never removed by a file.
  - Export merges into an existing file you pick (keeping the extension's `block`/`limit`/`downtime`, `apps.mac` and unknown keys, and bumping `generatedAt`) or writes a new one. Unconditional `block`, `limit … [per week]` and daily `downtime` lines are exported; section lines go to `block`/`limit` as sites, packages go under `apps.android`. Conditional lines and categories are not exported.

## 0.48.2

- Fixes the build break in PlaceProbe (a package name shadowed by a local variable, and a missing timestamp in the location refresh). Both were in the location code from 0.45.0 on.

## 0.48.3

- Changing a line's delay to a longer one (`hide reels delay 2h` → `delay 24h`) now swaps at once: the old line is no longer treated as loosening when another active line is the same rule with an equal or longer delay. Shortening a delay, or removing the rule, still waits.

## 0.48.4

- Status → Reliability → Battery now asks for Unrestricted with Android's own prompt, so it works while `protect` has the App info page locked.

## 0.48.5

- **Gaps notice.** When the accessibility service comes back after being off, or the phone restarted (including into safe mode), or the app was stopped, a notification and a Status row give the time window and the likely cause. Status → Reliability lists the last seven days. When the stop wasn't clean, the start is the last time it was seen running.
- **Audio after a closed picture-in-picture window.** Blocking now also takes audio focus for a moment and re-sends pause a few times, so YouTube's sound stops even when there is no media session to pause. Written without a phone to test on.

## 0.49.0

- **Extension heartbeat.** The app runs a small server on the phone's own loopback address (ports 47831–47835, needs the pairing token in Status → Browser extension). New command: `require extension firefox-nightly` (also `firefox`, `firefox-beta`, or a package name). That browser shows a block screen unless the Focus Filter extension has sent a heartbeat in the last 20 seconds and says it is allowed in private windows. A browser just woken from the background gets 6 seconds to catch up (only if the extension was seen in the last 3 minutes); the block lifts by itself when the heartbeat returns. Adding the line tightens; removing it waits the normal delay.
- **Rules kept for reinstalls.** The extension hands its focus-rules file to the app; a file that restricts as much as the stored one replaces it, a looser one waits the commands delay and must arrive again unchanged. A reinstalled extension fetches the committed copy back, so deleting and reinstalling isn't a bypass.
- Reliability shows a "Browser extension" check when a `require` line exists. The extension side is described in `EXTENSION-HEARTBEAT-SPEC.md`.
- Honest limits: anyone who can read the pairing token (it's yours) can fake heartbeats from another app such as Termux; this raises the bar, it isn't a lock. The server and block screen are Android code that has not been run on a phone.

## 0.49.1

- Build fix in GuardService (a nullable package name passed to the media silencer).

## 0.49.2

- Status → Protection → Device owner: when the app isn't the device owner yet, a live checklist walks through it: request the Settings unlock, turn on USB debugging (opens Developer options), remove accounts and other users (can't be checked by the app), copy or send the adb command, then the card turns to Yes. Once it is the owner and USB debugging is still on, a row reminds you to turn it off.

## 0.50.0

- `require browser X [except PACKAGES]`: X is the only browser that may open web pages, and it needs the extension (as `require extension`). Every other browser is blocked, and web pages shown inside other apps (web views and custom tabs) are blocked too. Apps after `except`, Settings, Play services and the Play Store are left alone. Removing the line is a loosening (waits the commands delay).
- Status → Browser extension → "Only browser": picks from the installed browsers on the supported list (Firefox Nightly/Beta/Release, Microsoft Edge and its Beta/Dev/Canary builds, Quetta) and writes the line. Changing browser removes the old line, which waits the delay.
- Chromium support for the heartbeat: the browser is told apart from the User-Agent header (Chromium has no `getBrowserInfo`); a Chromium heartbeat may be up to 75 s old before it counts as missing (service workers sleep), Firefox keeps 20 s.
- Device owner: a `require browser` line also makes that browser the forced default for web links; removing the line clears it.
- Block messages for a missing extension now name the right settings page for Firefox or a Chromium browser.
- Note: the version number in `app/build.gradle.kts` had stayed at 0.48.5 through the 0.49 releases (a sed that never matched); it is correct again here.

## 0.51.0

- Four pages instead of one long scroll: **Today** (waiting changes, the status dashboard), **Rules** (commands, downtime, music and video, App review), **Setup** (reliability, friend code, browser extension, Protection, device owner, Advanced) and **History** (recent blocks with reasons, weekly summary, every app, self-test). Today shows how many changes are waiting; Setup shows how many checks are open. Search switches to the right page. Arrange sections still works inside each page.
- Waiting changes show the exact time they apply, and the button now reads "Keep it as it is".
- Every command in the list has a plain-English sentence under it (for example "Blocks Reddit, when 22:00-06:00, loosening waits 6 h"). It only restates the line.
- "Build a rule with taps…" at the top of the rules list: pick a type, an app and a number; it shows the command and its sentence before adding.
- Changes say whether they apply at once or wait, and until when (after asking, and in the cool-off box).
- Switches that are the same as a command say so ("Same as the command: block instagram/reels").
- Long explanations fold behind "ⓘ What's this?"; warnings always show. Chips and tabs have larger tap areas.
- Not changed: the block screen already shows the rule that fired.

## 0.51.1

- `intent instagram/reels` (also explore, stories, home, snapchat/stories, snapchat/spotlight): asks "what are you here for?" and for how long when you reach that section, and again when the time is up. Adding it is instant; removing it waits like any intent line.
- Block screens now list anything already on its way that would let the app in, with when it arrives: an allow added to downtime, a removed or paused rule, a removed downtime schedule, switching downtime off, an app unblocked. The downtime block screen also says how to allow the app and how long that waits.
- Photo picker, file picker and other system pickers (matched by name as well as a list, since the package differs between Android versions) now open from an allowed app instead of being blocked by downtime.

## 0.51.2

- Downtime brightness: the switch is now called "Dim the brightness during downtime" (it said 20% even when you had picked another level), and the level sits right under it. Changing the level, or the wind-down brightness, never waits (the notification shade can change brightness anyway).
- The brightness is read back after it is written. If Android doesn't keep it, it tries again on the next look, and the Screen section says what happened ("Set to 20%" or "Android didn't keep the change (it reads 60%)"). It also says when "Modify system settings" is missing, the usual reason nothing changes.
- The newer 0–1 brightness value is written too, where Android allows it.

## 0.51.3

- Downtime now follows the loosening lock and strict sessions like everything else: removing a downtime schedule, allowing an app during downtime (scheduled or "start now"), and switching off "pause music and video" or "stop media" are refused inside a `lock` window and during a strict session, and the waiting time counts the same way. Only the screen options (brightness, dimming, black and white) stay outside it, because they are instant and only change how the screen looks.
- App review: while the lock or a strict session is on, the review does not approve anything new (blocks are still recorded); an app that was waiting for approval is looked at again after the lock ends.

## 0.51.4

- A fifth page, **Downtime**: schedules, allowed apps, "start downtime now", screen options, bedtime wind-down and music and video. **Rules** keeps the commands and App review.
- Setup folds away the things you touch once or only some people use (friend code, browser extension, how the app uses Accessibility, Advanced) behind "Show advanced setup (n)". Search opens it when the result is inside.

## 0.51.5

- Removing a `require extension` / `require browser` line now waits the written-rules (commands) delay, not the app-review delay. Before, it picked up the app delay (6 h) because it names browser apps.
- If the extension is running but "private windows" is off, the browser used to be blocked with no way in to fix it. Now it gets a one-minute window to open Add-ons and switch it on, at most once every 10 minutes. Normal tabs are still filtered in that minute; private tabs are the gap, which is why the window is short and rationed.

## 0.51.6

- The one-minute fix window now covers any tampering with the extension (removed, turned off, not responding, or private windows not allowed): the browser gets a minute inside to put it right, at most once every 10 minutes. Normal and private tabs are both unfiltered during that minute, which is the price of being able to fix it from inside the browser.
- New look: every section sits in its own softly tinted, colour-coded panel with cards on top; rows use the same two-line style as "Commands: your rules"; larger rounded cards and tighter, consistent spacing; the current tab is a tinted pill.
- Less clutter: sections other than the main ones (Status, Waiting, Commands, Downtime, Protection, Reliability, History) start folded; the old "Downtime and sleep" group is gone, so each downtime section is its own panel on the Downtime page. Section order and "Arrange sections" work as before; your saved folds are kept.

## 0.52.0

- **Block screen**: content now scrolls, so a long reason, the "why did you open this?" choices or the intent picker can't push the buttons off the screen; when only the wording changes (a countdown) the text updates in place instead of the whole screen being redrawn (that flicker also threw away a tapped answer); icon matches the block (🌙 downtime, 🧩 extension, 🚫 other); says "Loosening is locked until …" while the lock is on.
- **Today**: the headline card is tinted green or amber, and shows "Next: …" (the next change applying, downtime starting or ending, or a session ending) and "Blocked today: N".
- **Settings**: a ⚙ Settings page (from the row under the tabs) holds command settings, friend code, browser extension, the Accessibility explainer, Advanced, and Layout (Arrange, Collapse all, Expand all). Setup is now just Reliability and Protection.
- **Setup checklist**: Reliability shows only what still needs fixing; tap the summary for "Show all".
- **Commands**: one "Edit all commands as text" row and one "Tools" row (find an app, templates, manual, test, check) replace the repeated list; "＋ New rule" opens the tap builder.
- **Rule rows** show state: ⏳ "removes/pauses/starts in …" while a change waits, and 🔒 while loosening is locked.
- Long help text is now a small ⓘ you tap, and only text over 70 characters folds.

## 0.53.0

- **Bottom tab bar** (Today, Rules, Downtime, Setup, History) with icons and badge counts, above the system navigation bar; the Settings page is reached from the ⚙ button beside the search box.
- **Search box** always visible at the top of every page (tap it to search settings, rules and sections).
- **Swipe a rule**: right to pause or bring it back, left to remove it (with the same confirmation and delays as the buttons); a tap still opens the rule.
- **Live countdowns**: "Next: …" on Today and the ⏳ chips on rule rows tick while the app is open.
- **Empty states** with a hint instead of a blank card (no commands, no downtime, nothing blocked yet).
- **Contrast**: section titles are darker in light mode; the tint is slightly stronger.
- **Dialogs** use the same rounded card colour and blue buttons as the rest of the app.
- Not done: dragging rules into a new order. Reordering would rewrite the lines through the delay engine (a remove plus an add), which would queue as a loosening change.

## 0.54.0

- **Quick tour** (4 steps) offered once on first launch of this version, and any time from Settings → Layout → Take the tour.
- **What's new** card on Today for each new version, with "Take a quick tour" and "Got it".
- **History**: a 7-day bar chart of blocks per day, and the most-blocked app of the week.
- **Rule rows** have a coloured edge matching the rule type (dim when paused).
- **Haptics**: a tick when a swipe passes the point where it will act, and when a section opens or folds; sections fade in when opened.

## 0.55.0

- **Personal note** (Settings → Personal): one line in your own words, shown on every block screen and pause screen. Changing it never waits.
- **App icons** beside app names in rule rows, the allowed and blocked lists, History, and large on the block screen.
- **Rules grouped by type** under small headings (Blocks and hides, Limits, Allows, Sessions, Protection, Other, Definitions); headings only show when there is more than one group.
- **Progress ring** on Setup (checks passing out of total).
- **Accent colour** (Blue, Purple, Teal, Pink) and **Row size** (Comfortable or Compact) in Settings → Appearance.
- **Widget** turns green when the guard is running and amber when it isn't, and shows the "Next: …" line when no session is running. The "next change" logic now lives in `core/NextUp.kt`, shared by the Today card and the widget.

## 0.56.0

- **Screen time today** card on Today: your top three apps by foreground time since midnight, with bars (needs Usage access; the card links to the setting if it is off).
- **Limit rules show progress**: a bar and "22 of 30 min today", turning amber at 80% and red when used up.
- **App page**: tapping an app opens one screen with its icon, today's screen time, categories, the rules that name it, and why it is or isn't blocked right now, with Copy package name, Block it and Categories.
- **30-day heatmap** in History (columns are weeks, darker means more blocks).
- **Launcher shortcuts** (long-press the app icon): Why was this blocked?, Search, Downtime.
- **Command editor suggestions**: tappable chips above the text for action words, then app names (inserts the package name), then `when`, `delay` and `except`.
- **Pure black cards** switch (Settings → Appearance) for dark mode on OLED.

## 0.57.0

- **Focus session screen**: a full-screen countdown ring with the session name, time left, what it blocks and End early (not shown for strict sessions). Opens from the session row on Today, the Focus session quick action, or by tapping the widget while a session runs.
- **Page transitions**: a short slide and fade between pages, and a bounce on the selected tab icon.
- **Swipe between pages**: swipe sideways on the content (not from the screen edges, and not on a rule row, which has its own swipe).
- **Templates gallery**: starter templates are now a two-column grid of tiles (tap to select, then Add selected), with three new ones: Study block, Work hours, Social diet.
- **Weekly report** card on Sundays (blocks this week against last week, best day, most blocked app, streak) with Share (as text).
- **Quick actions** on Today: pick up to four of Why was this blocked, Search, Downtime, Focus session, Screen time, Weekly report, Tour (Customize chip).
- **Haptics**: a firm tick when a change applies now, a light tick when it is queued, a reject buzz when refused.
- **Wide screens and landscape**: content is limited to 640 dp wide and centred.

## 0.58.0

- **Decluttered**: Quick actions now sit in the Status card's chip row instead of a section of their own; the Status detail rows (accessibility, protection, downtime, limits) are behind "Show details"; Settings has one Appearance section (note, block screen style, accent, pure black, row size, layout, tour) instead of Personal, Appearance and Layout.
- **Tour from your own data**: the tour quotes your first rule and its plain-English meaning, your downtime, and your sessions; a new step covers downtime and sessions.
- **Block screen style** (Settings → Appearance): Standard, Minimal (plain black, no icon) or Breathing (a slow pulsing circle).
- **Empty states**: an app list with nothing in it (allowed, blocked, approved) shows a hint and an Add row.
- **Undo-style notice**: queuing a change shows a bar above the tabs, "Removes in 6 h" with Cancel, for nine seconds.

## 0.59.0
- Settings is now a normal tab (Today, Rules, Downtime, History, Settings); the hidden ⚙ page is gone. Health checks, Protection, Friend code, Browser extension, Rule settings, Look and feel, Advanced and About accessibility all live there.
- Tab badges are a small orange dot instead of numbers.
- One accent colour for the whole app on neutral panels; green/orange/red only for status. Nine accent options including Graphite.
- Every page has a title and subtitle; section names tidied ("Your rules", "Edit as text", "Rule settings", "Look and feel").
- Firefox heartbeat tolerance raised (45 s, Chromium 90 s) so a sleeping background page no longer shows the block screen; the block message now says how long ago the extension was last heard from.

## 0.60.0
- One rule language with the browser extension and FocusLock: `downtime` lines only set the hours, `block everything when downtime` does the blocking (`strict` also blocks the Allowed apps), `lock when …` and `lock until …` stop loosening, `app:` is accepted before app names. Saved rules are rewritten once so nothing gets looser.
- The same pages as the other apps: Today, Rules, Protection, History, Settings. Downtime is inside Rules; health checks, device protection and the friend code are on Protection.
- Same look: plain section headings on grouped cards, drawn tab icons, black block screens with a large thin countdown, and the FocusLock padlock as the app icon.
