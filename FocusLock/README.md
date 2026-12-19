# Focus Filter Suite for Mac

(The code, bundle IDs, launchd labels, `/var/db/focuslock`, binaries and `focuslockctl` keep the old FocusLock name so upgrades keep working.)

A Cold Turkey-style blocker for macOS: block apps and sites on a schedule or for a fixed
time ("lock me out for 20 minutes"), resistant to clock changes. Instead of a password it uses
**delays**, the same model as the Focus Filter Suite extension: every tab has its own delay
(default none). Anything that makes Focus Filter Suite stricter happens at once; anything that makes it
looser waits out the delay of the tab it belongs to.

> **Status: early dev build.** `swift build` passes for every target. The 361 unit tests compile and were run
> against a stand-in for XCTest (no Xcode on the build machine); all pass except
> `RulesTests.testWarningsAppearBeforeALimitOrALock`, which predates the suite work. The tests also run every case
> file in `../suite-tests/rules/` and check every example in the Pixel app's rule manual loads. The background service has not been
> re-tested installed since the suite features (sync, sessions, streaks) were added.

## One rule language

The Mac reads the same rule language as the Pixel app and the extension (SUITE-SPEC.md §9). A line that is correct
there but that the Mac can't do (for example `mute`, `require browser`, `instagram/reels`, `when charging`, or a
session with `only`) is kept and listed as "Not on this device", never refused, so a rules file from another
device always loads. Removing such a line still waits like removing any restriction. Sessions may say
`start 09:00 weekdays` (they start by themselves) and `break 5m` (the Mac keeps them running instead).

## The delay rule

Each tab (**Schedules, Apps, Websites, Extensions, Curfew, AI**) has its own delay in seconds, set at
the bottom of the tab. The default is 0, so nothing is slowed down until you raise a delay.

| Happens at once (stricter) | Waits for that tab's delay (looser) |
|---|---|
| Start or extend a lock, or upgrade it to a full lock | *(A running timer lock can't be ended early, so there is no unlock and the Lock tab has no delay. Downtime from a schedule is different, see below.)* |
| Add a schedule, app, website or protected Firefox extension | **Schedules / Apps / Websites / Extensions:** remove one (not during curfew hours) |
| Make a schedule longer, add days, or strengthen its mode | **Schedules:** shorten it, remove days, disable it, weaken its mode |
| Make a tab's delay longer | Make a tab's delay shorter (waits that tab's *current* delay) |
| Cancel a waiting looser change ("I changed my mind") | **Uninstall Focus Filter Suite** waits the *longest* delay of all tabs (never while locked) |

**AI filter (AI tab).** Paste an Anthropic API key, write what should be blocked (there is a default
you can edit) and switch it on. The background service lists every installed app
(`/Applications`, `/System/Applications`, `~/Applications`) and asks Claude Haiku 4.5, the same model
as your extension, whether each one breaks your rules, using only the app's name, bundle ID and
category. Apps it rejects are **blocked all the time**, not just during a lock. New apps are picked up
within a minute.

- A new app that hasn't been judged yet gets a 90 second window. After that it is **blocked until the AI
  can answer** (offline, bad key, rate limit). The service retries every 20 s and re-judges as soon as the
  AI is reachable. System apps in `/System` are never blocked just for being unchecked.
- Stricter and instant: saving a key, turning it on, adding to the end of the rules, blocking an app
  again. Looser and delayed by the **AI tab's delay** (and refused during curfew): allowing an app the AI
  blocked, rewriting the rules, turning the filter off, removing the key (which also turns it off).
- Changing the rules makes every app get judged again. The key is stored only in the root-only state
  file and is never sent to the app or logged.
- CLI: `focuslockctl ai`, `ai key <key>`, `ai on|off`, `ai criteria <text>`, `ai list`, `ai allow <app>`,
  `ai block <app>`.
- Not covered: Homebrew formulae, scripts and other command-line programs.

**Curfew.** An optional daily window (say 22:00-06:00) during which you can't *start* anything
that loosens Focus Filter Suite: removing things, loosening a schedule, shortening any delay, uninstalling.
Stricter changes still work and changes that were already waiting still finish. Turning the curfew
on or widening it is instant. Turning it off or narrowing it waits the **Curfew tab's own delay**,
and that request can be started at any time, even inside the window (otherwise you could never
turn it off). `focuslockctl curfew on 22:00 06:00` / `curfew off`.

**Always-on protection.** Focus Filter Suite's own files (the daemon, the watchdog, the app, the launch files and
the backups) carry the immutable flag all the time, not only during a lock, so they can't be deleted or
changed, even with `sudo rm`, until the flag is cleared. A lock always forces it on. Turning it on is
instant. Turning it off (Lock tab > Protection, or `focuslockctl protection off`) is a looser change: it
waits the longest delay of all the tabs, like uninstalling, and can't be started during curfew.

**Paused, not lost.** Like the extension, a removed app, website or protected extension is not
thrown away: once its delay has passed it moves to a **Paused** list at the bottom of its tab.
Nothing in Paused is enforced. **Restore** (put it back) is instant, and so is **Delete**
(permanent, needs a second tap), because neither loosens anything. From the command line, `add-*`
restores and `forget-app` / `forget-domain` / `forget-extension` delete for good.

**Schedules for single items.** Every app, website and extension can have its own time windows
(the "Add schedule" button under it). An app or website is blocked during every lock, *and* whenever
one of its own windows is open, lock or no lock. Adding a window blocks more, so it is instant;
deleting, switching off or shortening one waits that tab's delay. Extensions work the other way
round because they are protected all the time by default: with no window they stay protected
always, with windows they are protected only while one is open (and during any lock). So an
extension's *first* window narrows its protection and waits the Extensions delay, and deleting its
*last* window puts it back to always protected, which is instant. Windows are kept while an item is
Paused (Restore brings them back) and removed when it is deleted for good. CLI: `windows`,
`add-window`, `remove-window`.

**Script rules.** The Apps tab's "Add script..." (CLI `add-script yt-dlp`) blocks command-line tools
and scripts, which have no bundle ID. A running program is closed when its name, or one of the first
three words of its command line, contains the text, so Homebrew's `python /opt/homebrew/bin/yt-dlp url`
is caught (add `yt_dlp` too for `python -m yt_dlp`). Later arguments (a URL, a file you are editing)
are ignored. They are listed with the apps, so schedules, delays and Paused work on them the same way.
They do not stop `brew install` or `pip install`, and copying the script to a new name gets round them.

**Import / export.** The Lock tab has "Export settings..." and "Import settings..." (CLI
`export-settings <file>` / `import-settings <file>`). The file holds schedules, apps and script rules,
websites, extensions, per-item schedules, every tab's delay and the curfew, but not the AI key or AI
settings. Import only ever *adds* what the file has and this Mac doesn't, so it is stricter and instant;
it never removes or edits anything, and paused items are not imported. The file's delays and curfew go
through the normal rules (shorter or narrower waits for its delay).

**No Websites tab, and no hosts file.** Websites are blocked by the browser extension, which reads the app's rules
(`GET /rules`, see `docs/extension-heartbeat.md`). The app no longer edits `/etc/hosts`: the first run of this version removes
the block an older version wrote.

Waiting changes count down on the monotonic clock like a timer, so moving the date, sleeping or
an offline reboot can't speed them up. They show in the Lock tab ("Waiting changes") and in
`focuslockctl status`. There is no password any more: the delays are the only bypass.

## The Focus Filter Suite app

`scripts/install-dev.sh` installs **FocusLock.app** (shown as Focus Filter Suite) into /Applications and a background
service. Open it from Applications / Spotlight / the Dock or the menu-bar padlock. The window has the five tabs every
Focus Filter Suite app shares (SUITE-SPEC §2):

- **Today** - status, start a lock, waiting changes (with Cancel), focus sessions, your devices and **Lock everywhere**.
- **Rules** - the rule lines. **New rule** offers the suite's kinds: Block, Allow, Limit, Downtime, Lock, Ask why first,
  No loosening. Edits are a draft until **Apply**; stricter parts apply at once, looser ones wait the delay.
- **Protection** - Checks · This device · Browsers · Partner · Making loosening harder.
- **History** - streaks and stats, the weekly report, why things were blocked, the event log.
- **Settings** - Look · Sync · AI · Data · Help.

Colours come from one shared theme (`Theme.swift`) with the suite's light and dark values. Help text is one sentence
with a **More** link for the rest.

**Dock icon.** `swift scripts/make-icon.swift` (run in `FocusLock/`) draws the white padlock on the navy gradient and
writes `Resources/AppIcon.icns` (16-1024 px, @1x and @2x) and `Resources/AppIcon.png`.

## Focus sessions, streaks and sync (suite 0.3)

**Focus sessions** use the same words as the Pixel app. Write `session deep 50m` (1 minute to 24 hours), optionally
`strict` and `block TARGETS`; other lines can say `when focus deep`. Start one on Today or with
`focuslockctl session start deep`. Starting is instant (starting again extends, never shortens); ending early waits the
Rules delay; a **strict** session can't be ended early and, while it runs, nothing that loosens can start (like quiet
hours). `start 09:00 weekdays`, breaks and calendar sessions are described under suite 0.4 below; `only` is refused
on the Mac with a message saying so.

**Streaks** count clean days the same way as the Pixel app: a day is clean when no loosening went through on it.
History shows the current and best streak, clean days, and this week's sessions. `focuslockctl streak` prints them.

**Gist sync** (Settings > Sync): paste a GitHub token with the `gist` scope and the id of a private gist. Both are kept
in the System keychain by the background service, never in a file. Every 5 minutes, and when something changes, the
Mac reads the gist and:

- imports `focus-rules.json` (new lines at once; removals wait the Rules delay),
- reads the delays in `settings.json` (stricter wins: a longer delay applies at once, a shorter one waits like a
  shorter delay set here), and writes its own delays back when they change,
- applies a new `lock.json` once, through the normal lock path (a full lock until its end time by the trusted clock),
- writes `device-<id>.json` (name, locked until, downtime, protection, focus session).

Today lists every device in the gist (a device not seen for 15 minutes is marked). **Lock everywhere** locks this Mac
at once and writes `lock.json` for the others. Turning sync off waits the longest delay. CLI: `focuslockctl sync
[status|now|off]`, `focuslockctl lock-everywhere <minutes> [why]`.

## Suite 0.4 (SUITE-SPEC.md §10)

- **Rules from other devices always load.** A `define` the Mac can't evaluate (`define onpower = charging`) is kept as
  "not on this device", and so are the `when onpower` lines that use it. Writing a `define` for a name already in use
  waits the Rules delay whichever device it was written for (it would switch those lines on, or widen them).
- **Browsers:** Protection > Browsers lists Chrome, Edge and Firefox always (plus Zen and other Chromium browsers when
  present). Each is protected only when the extension is installed there and its own heartbeat answers: Chrome, Edge,
  Firefox, Zen and the other Chromium browsers each have their own secret and are watched independently, so a browser
  running without the extension shows as such and is closed ~90 s after it starts once it has been watched before.
- **Icons:** tabs, rule kinds and device kinds use `design/icons/*.svg`, turned into template images by
  `scripts/make-icons.swift` (writes `Sources/FocusLockCore/SuiteIconData.swift`; run it again after the SVGs change).
- **Breaks:** `session deep 50m break 5m every 25m` pauses the session's blocks for 5 minutes every 25 (break 1-60 m,
  every 5 m or more); the session keeps running and a strict one still refuses loosening during a break.
- **Calendar sessions:** `session study when calendar "Study" block reddit.com` runs while an event whose title contains
  "Study" runs (the app asks for Calendar access and sends the events of the next hour). The event ending, even early,
  ends it, except a **strict** session, which keeps the end it had when it started. `session deep 50m when calendar`
  also runs at most 50 m with an event and can still be started by hand (then the event never shortens it).
- **Guided setup** on Today: name this device, protection checks, sync (optional), first rule, partner (optional).
  Today also shows each synced device's protection health.
- **Partner approves from any device.** A change waiting for the partner is written to the gist's `requests.json`.
  Set a shared partner code key (Protection > Partner, with the partner password; the partner puts it in an
  authenticator app). A 6-digit code typed on any device approves there; the approval in `approvals.json` carries
  only the code's time step and an HMAC-SHA256 proof made with the key, never the code or the key. Each device checks
  the proof, accepts each time step once (no replay), only for its own requests, and within 7 days.
- **Clean-day calendar** in History: a month grid, clean days green, days with a loosening marked, today outlined.
- **Links:** `focusfiltersuite://session?name=deep` starts the session written as `session deep ...`;
  `focusfiltersuite://today` (or rules, protection, history, settings) opens that tab. Any app or page can open a link,
  so links can only start a session you wrote (a strict one asks first) or open a tab: there is no link to end, pause,
  unlock, approve or change anything, and any other link is ignored.
- **Accessibility:** icon-only buttons and status icons have VoiceOver labels, text follows Settings > Look > Text size,
  there are no animations, and muted text is at least 4.5:1 on cards in both themes (6.4:1 light, 6.6:1 dark).

## What it is

```
 FocusLockApp (your user)          focuslockd (root LaunchDaemon)
 menu bar + full-screen overlay    owns the state, enforces locks
        |        XPC (com.focuslock.daemon)        |
        +------------------------------------------+
 focuslockctl (CLI, same XPC)                       |
                                    FocusLockCore (all the logic, unit tested)
```

| Piece | Where | Does |
|---|---|---|
| **FocusLockCore** | `Sources/FocusLockCore` | Timer, trusted clock, schedules, delay queue, state file, block-list matching, the old hosts-file cleanup. No UI, no root. |
| **focuslockd** | `Sources/focuslockd` | Once a second: advances the engine, kills blocked apps, relaunches the overlay. Serves XPC. |
| **FocusLockApp** | `Sources/FocusLockApp` | FocusLock.app: Dock icon, settings window (SwiftUI), and the full-screen overlay for "full lock". The overlay has no buttons, just the countdown. |
| **focuslockwatchdog** | `Sources/focuslockwatchdog` | Second root service. Every 5 s it checks the daemon's files and that it is running, and repairs what it can. The daemon does the same for the watchdog. |
| **focuslockctl** | `Sources/focuslockctl` | CLI to drive the daemon without the GUI (great for VM testing). |

## Build order (as discussed)

1. **Timer logic** (`FocusLockCore`) - start here: `swift test`.
2. **Overlay** - `swift run FocusLockApp` opens the app; it needs the daemon for status.
3. **Daemon** - `scripts/install-dev.sh`, then drive it with `focuslockctl`.

### 1. Run the tests

```
swift test
```

The tests that matter most are in `LockEngineTests.swift`:

- the timer ignores the wall clock moving forward/back
- a reboot while the Mac is online credits the time it was off
- a reboot while **offline** never shortens the lock (it credits the downtime later, once network time confirms it)
- moving the date before rebooting gives no extra credit
- waiting (delayed) changes ignore the wall clock and survive restarts and offline reboots
- additions apply at once, removals wait, and putting an item back cancels its removal (`ConfigDiffTests`, `LockEngineTests`)
- a state file from an older version (with a password) still loads

### 2/3. Try it in a VM

```
scripts/install-dev.sh                       # builds (debug), installs, starts daemon + app
focuslockctl status
focuslockctl start 1                         # 1-minute full lock (overlay on every screen)

focuslockctl add-domain reddit.com           # stricter: instant
focuslockctl add-schedule Nights 22:00 07:00 1,2,3,4,5,6,7
focuslockctl remove-domain reddit.com        # looser: waits for the delay, see `status`
focuslockctl cancel <id>                     # cancel a waiting change (instant)
focuslockctl set-delay websites 600          # that tab's delay in seconds: longer is instant, shorter waits
```

**Trying the delays quickly:** set a tab's delay low with `focuslockctl set-delay rules 60`
(longer is instant, shorter waits the old delay), then watch a removal take effect. There is no kill switch
and no dev removal script: protected files are restored and the services restart if they are stopped. Logs:
`/var/log/focuslockd.log`. The supported way to remove Focus Filter Suite is `focuslockctl uninstall`.

## How the requirements are met

| Requirement | How |
|---|---|
| Block apps on a schedule | `Schedule` windows (weekdays + start/end, overnight supported, fixed time zone). Daemon kills matching processes (SIGTERM, then SIGKILL after 3s). |
| "Block my computer for 20 minutes" | Timer lock; `--full` mode shows a full-screen overlay on every display, hides the Dock/menu bar and blocks Cmd-Tab, Force Quit and logout while it is frontmost. |
| Can't bypass by changing date/time | Timers count down with `mach_continuous_time` deltas only (never the wall clock). Schedules use a trusted clock: network-anchored (SNTP, median of 3 servers), then advanced monotonically. Time-zone changes don't move a schedule because it keeps the zone it was created in. A moved system clock is detected and logged. |
| Reboot / sleep tricks | Sleep counts (continuous clock). After a reboot only uptime is credited immediately; time spent off is credited only once network time confirms it. Unverified or offline => lock gets longer, never shorter. |
| Looser changes are slow, stricter ones are instant | The delay rule above. Every looser change goes into a queue inside the daemon with a countdown on the monotonic clock; the app, CLI and overlay can only add to the queue or cancel from it. |
| Can't shorten a running lock | `startTimer` only extends or upgrades; it never shortens or downgrades. |
| Never kill the system | `BlockMatcher` has a protected list (Finder, loginwindow, Dock, WindowServer, `/System/Library`, `/usr/bin`... and Focus Filter Suite itself). |

## Honest limits

- **Not literally impossible to bypass.** Anyone with admin rights and physical access can boot
  to Recovery, disable SIP and delete files. The goal is friction, and that is how Cold Turkey
  works too. Specifically, a root user who knows the design can: boot into Recovery or Safe
  Mode; `bootout` the daemon **and** the watchdog within the same ~5 second window (nothing is
  left to revive either); or `chflags noschg` the files and write a fresh stand-down marker
  (`/var/db/focuslock/guard/standdown.flag`) after clearing the flag on the guard folder. Each
  extra step costs time and is logged, which is the point: it turns an impulse into a project.
- **App blocking is by polling** (1 Hz), so a blocked app can flash for up to a second. Apple's
  Endpoint Security framework fixes that but needs an entitlement you request from Apple.
- **Website blocking is the browser extension's job.** Browsers without it (or with it switched off, which the heartbeat guard
  catches) don't block sites, and other apps that open web pages aren't covered. A Network Extension content filter would cover
  everything (it is entitlement-gated).
- **State file is JSON in a root-only folder**, not signed. Root can edit it.
- **A corrupted state file with a corrupted backup starts fresh** (no lock) rather than failing closed.
- **SNTP is unauthenticated**, so a big jump forward is only believed once HTTPS time (apple.com, cloudflare.com,
  google.com) agrees. Replies must echo a random number sent in the request, over IPv6 or IPv4.
- **Browsers the extension can't be forced into don't block sites.** Firefox, Zen, Chrome, Brave, Edge, Chromium and
  Vivaldi are covered. Safari, Arc, Orion, Opera, DuckDuckGo, Tor Browser and any app with its own web view are not.
  The workaround is a rule: `block app:Safari` (and the others you don't use).
- **Apps are recognised by bundle ID and name.** A copy of a blocked app with both changed (and re-signed ad hoc) is a
  different app as far as the blocker knows. Script rules match command words, so a renamed script slips past them too.
  A renamed copy can't pose as Finder, the Dock or Focus Filter Suite to avoid being stopped: those names only count
  where the real programs live.
- **The browser heartbeat can be faked** by someone who digs its secret out of the browser profile and sends beats
  while the extension is off. The extension is force-installed and can't be switched off in the browser, so this only
  matters if the policy itself is removed (which needs admin rights and is put back within 30 seconds).
- **Sync needs the network.** Blocking api.github.com (another firewall, a hosts entry made as admin) stops this Mac
  seeing new `lock.json` files and settings; nothing it already has loosens. Anyone with the gist token can lock every
  device or raise every delay, which is the point, and can ask for shorter delays, which still wait.
- **A second admin account, or Safe Mode,** is outside what one user's lock can stop: an admin can `sudo` their way
  through the steps above, and Safe Mode may not start third-party services. Blocked apps are stopped for every
  logged-in user, though, not only the one at the screen.
- **Only the installed app and CLI can talk to the daemon.** On every new connection the daemon pins the code hash
  (cdhash) of `/Applications/FocusLock.app` and `/usr/local/bin/focuslockctl`, if they are signed (ad-hoc is enough)
  and root-owned, and the system refuses any other process. A reinstalled client is picked up within about 10 s.
  `install-dev.sh` signs every binary for this. If neither client can be pinned the daemon logs `xpcUnpinned` and
  accepts any local client. With an Apple Developer account, put your team ID in `XPCProtocol.swift` instead.
  Distribution needs the $99/yr account; running your own builds does not.

## Stage 4: hardening (built)

What now happens while Focus Filter Suite is installed:

| Attack | What stops or undoes it |
|---|---|
| Drag FocusLock.app to the Trash, or use an uninstaller app | While a lock runs (or is waiting to start), the app, the daemon, the watchdog, the CLI, all three launchd plists and the backups carry the **system immutable flag** (`chflags schg`). Finder, `rm`, and uninstaller apps get "Operation not permitted". |
| `sudo rm` / `sudo chflags noschg` then delete | The **watchdog** notices within about 5 seconds, restores the missing or replaced files from the backups in `/var/db/focuslock/guard`, reloads the service and logs it. |
| `sudo launchctl bootout` or `kill -9` of the daemon | `KeepAlive` restarts a killed daemon at once; the watchdog bootstraps an unloaded one (it even undoes `launchctl disable`). |
| Doing the same to the watchdog | The daemon restores and reloads the watchdog the same way. |
| Removing the browser extension to unblock sites | The extension is force-installed, and the browser is closed if it stops checking in. |
| Changing the date/time | Unchanged from before: timers use the monotonic clock only. |
| Quitting the app | `KeepAlive` relaunches it (full-lock overlay is also relaunched by the daemon). |

**Firefox extension protection** (Extensions tab, or `focuslockctl add-extension <addon-id> <name> <https-url-or-path-to-signed.xpi>`):

1. *Force-install.* The daemon writes Firefox's enterprise-policy plist
   (`/Library/Preferences/org.mozilla.firefox.plist`, `ExtensionSettings` with
   `installation_mode = force_installed`). Firefox installs the add-on itself, greys out
   Remove/Disable in about:addons, and re-installs it if it vanishes. It takes effect the next
   time Firefox starts. A local `.xpi` is copied to `/Library/Application Support/FocusLock/extensions`.
2. *Fallback.* If a profile that had the add-on active no longer has it, Firefox is closed (after
   a 90 s start-up grace) until it is back. macOS has no free way to cut the network of one app,
   so "no Firefox" is the equivalent.

Limits: Firefox only installs **signed** add-ons, so an add-on you build yourself must be signed
on addons.mozilla.org (unlisted is fine). Another browser, or a fresh Firefox profile that never
had the add-on, is not covered by the fallback (the policy still installs it there). Adding an
extension is instant; removing one waits for the Extensions tab's delay.

**Supported removal:** *Open Focus Filter Suite > Lock tab > Uninstall Focus Filter Suite...*, or `focuslockctl
uninstall`. It is a looser change, so it waits for the longest delay of any tab, is refused while a lock is running
(and dropped if one is running when the delay ends), and can be cancelled while it waits. When
it fires, the daemon unlocks the files, tells both services to stand down, and runs a one-shot
launchd job that removes everything including the `/etc/hosts` block.

`focuslockctl log` (or *Show recent tamper events* in the app) lists what the protection did:
restored files, revived services, clock changes, uninstall requests.

Reinstalling while a lock is running is intentionally awkward: `install-dev.sh` unlocks the
files itself, so run it only when you actually want to replace the install.

### Still not built

1. **Admin-account demotion** during a lock so `sudo` stops working. Left out on purpose: if it
   goes wrong you can lose `sudo` on your only admin account. It needs a second admin account
   and an unconditional restore path, so it will be a separate opt-in.
2. Endpoint Security for blocking launches; Network Extension for sites (both need Apple entitlements).
3. Detect Date & Time / Network pane changes and revert them.

## Safety rules while developing

- Develop in a VM and snapshot before each stage. A stuck overlay on your real Mac is a bad afternoon.
- Test with 1-minute locks.
- Take a Time Machine backup before the first install on a real Mac.
- Don't put password managers, your email 2FA app, or anything urgent on the block list.

## Signed, self-healing state

The daemon's saved state (`state.json`) is stored in a signed envelope (HMAC-SHA256, random root-only `state.key`) with a revision counter, and a signed snapshot is kept every ~20 seconds (last 6, in `snapshots/`). On start-up, if the file was edited by hand, deleted, damaged or swapped for an older copy, the newest valid snapshot is restored and a `stateRestored` event is logged (`focuslockctl log`). An old unsigned file is accepted once and signed (`stateSigned`). If nothing valid is left, your settings are kept as they are and `stateTampered` is logged, so a bug can never wipe them.

Limit: the key is on the same Mac, so an administrator who finds and uses it can still forge a state. This stops hand-editing and rolling an old file back, not a determined admin.

## Delay reductions

A global setting (Lock tab, or `focuslockctl reduction percent N delay S`). Shortening any delay (every tab, Curfew included) waits `percent/100 x that delay's current length` (percent 100 to 1000, default 100 = the old behaviour), and the old delay keeps governing meanwhile. Raising the percentage is instant; lowering it waits "delay for lowering" (default 1 hour) x the percentage. Raising that delay is instant; lowering it waits its current value x the percentage. Lowering can't be started during curfew. It is not in the settings export, so an import can't weaken it.

## Curfew rules

The curfew hours have two separate switches (Curfew tab, or `focuslockctl curfew blocks|pauses on|off`):
- **Block starting looser changes** - during the hours, nothing that loosens Focus Filter Suite can be started (the original behaviour).
- **Pause waiting delays** - during the hours, changes that are already waiting stop counting down and carry on afterwards. Only the time outside the hours counts; nothing is voided.

Both are on by default (a curfew saved before this existed keeps both on). Switching a rule on is instant; switching one off, like narrowing or turning off the curfew, waits the Curfew delay (which itself pauses during the hours when pausing is on).

## Firefox heartbeat guard

Besides the force-install policy and the profile watcher, Focus Filter Suite can require a heartbeat from the Focus Filter Suite extension: it sends a small request to a localhost-only listener once a minute (port and secret come from the policy file, see `docs/extension-heartbeat.md`). If Firefox is running and no valid beat arrives for 90 s (60 s after launch), Firefox is closed. This also catches safe mode, a disabled or broken extension and a profile without the policy. It applies from the first run, so until the extension is installed and beating, Firefox is closed again each time it is opened. The same listener lets the extension keep its settings with Focus Filter Suite (`PUT /state`) and take them back after a reinstall (`GET /state`, `GET /rules`); see `docs/extension-heartbeat.md`. Zen gets the same policy (`/Library/Preferences/app.zen-browser.zen.plist`) and is guarded from the moment it has sent a heartbeat while it was the only browser running; until then it is left alone. Toggle: Extensions tab or `focuslockctl heartbeat on|off`; on is instant, off waits the Extensions tab delay and can't be started during curfew.

Limit: Firefox, running as you, has to read the secret from the policy file, so a determined local user could read it and send beats by hand. It stops accidents and casual bypasses, not a determined one.

## Ending downtime from the black screen

While a schedule's downtime is running (and no timer lock is), the black screen has an **End downtime early...** button. It asks to end the downtime: a looser change, so it waits the **Schedules** tab delay (shown as a countdown on the black screen, with a Cancel button) and can't be started during curfew hours (and with curfew set to pause delays, the countdown pauses during them). When the delay is up the schedules stay paused until the windows open at that moment would have ended; the next window starts as usual. With no Schedules delay it ends at once. A timer lock ("Lock now") still can't be ended early. CLI: `focuslockctl end-downtime`.

## Download guard (yt-dlp)

Its own list of categories (separate from the AI filter's app rules) and its own optional schedule, set in the AI tab.

- When a yt-dlp / youtube-dl run starts, the daemon pauses it at once, looks the video up (title, channel, description), asks the AI whether it falls in one of the categories, then resumes it (allowed) or kills it (blocked).
- Fail closed: no API key, offline, unreadable page, batch files (`-a`), searches (`ytsearch:`) and more than 5 URLs are all stopped. A decision is cached for 10 minutes; failures are never cached. A check that takes over 40 seconds is stopped.
- Schedule: no window means always. With windows it applies during them, and always while a lock is active.
- Stricter is instant (switch on, add or re-activate a category, widen the schedule). Looser (switch off, deactivate a category, narrow the schedule) waits the Downloads delay, which has its own setting under the download guard in the AI tab (CLI: `focuslockctl set-delay downloads <seconds>`) and can't be started during curfew when "block starting looser changes" is on.
- Needs the AI API key. Only the video's title, channel, description and URL are sent.
- Limits: a renamed copy of yt-dlp, other downloaders, another machine, playlists (judged from the page info), and the first ~1 s before the process is paused.
- Ghost categories: deactivating a category (after the delay) doesn't delete it. It stays listed, greyed out and not checked, so you can re-activate it instantly or delete it (deleting a ghost loosens nothing, so it's instant). Adding the same text again also brings it back.
- CLI: `focuslockctl downloads [on|off|add-rule|remove-rule (deactivates)|delete-rule|add-window <HH:MM> <HH:MM> <days>|clear-windows]`.

## Rules and limits (from Focus Filter Suite 2.31)

Two tabs, **Limits** and **Rules**, bring the extension's written rules to the Mac. Limits is a friendly view of the same rules.

**Written rules** (one per line, `focuslockctl rules`):

```
block app:Steam, reddit.com
block app:Discord when 09:00-17:00 weekdays
unblock reddit.com when weekends          # an exception
limit app:Steam 1h30m                      # daily time limit, apps only
check gaming, "celebrity gossip" on app:Steam   # the AI judges the app against these categories
uncheck gaming on app:Steam
downtime 23:00-07:00 daily                 # what `downtime` means in a condition
define work = 09:00-17:00 weekdays         # a named condition
block app:Steam when work delay 2h
```

- **Conditions:** `09:00-17:00`, `weekdays`, `weekends`, `mon,tue`, `daily`, `downtime` (a downtime schedule is running, or a `downtime` rule matches), `usage app:Steam over 20m`, names from `define`, combined with `and` / `or` / `not` / brackets.
- **Which rule wins:** the most specific target; `unblock` / `unallow` cancel a block / allow of the same or broader scope; at the same level block beats allow.
- **Apps and sites:** apps are matched by bundle ID or name (3+ letters, contains). Websites are blocked as a whole domain by the browser extension. Rules can't hide parts of a web page (`hide`) or time a website: those need the browser extension.
- **Time limits:** a limit is a rule that blocks the app once its time today is used up. The Focus Filter Suite app reports which app is in front every 5 seconds and the daemon counts it per local day. Killing the app stops the counting until it is relaunched.
- **AI checks:** `check CATEGORIES on app:NAME` asks Claude (the same API key as the AI tab) whether the app is mainly about those categories, once per app and category list. Blocked if it matches, and blocked after 90 seconds if the AI can't be reached, until it answers. Only the app's name, bundle ID and store category are sent.
- **Delays (own Rules tab delay):** adding a rule that restricts (block, limit, check, downtime) is instant. Adding `allow`, `unblock` or `uncheck`, widening a named condition, or removing a restricting rule waits the Rules delay (a line's own `delay 2h` can only make it longer). Removing a loosening rule is instant. Curfew's "block starting looser changes" applies.
- **Ghost rules:** a restricting rule that was removed stays listed as paused. Restoring it is instant; deleting it is instant (it enforces nothing).
- **Changing a limit:** lowering it is instant; raising it adds the new limit now and removes the old one after the delay, so the stricter one rules until then.
- **CLI:** `focuslockctl rules [list|add|remove|restore|delete]`, `focuslockctl limits [add <app> <minutes>|remove <app>]`, `focuslockctl set-delay rules <seconds>`.
- **Not included yet:** rules aren't part of export/import settings, and `everything` / `otherwise` targets (use a downtime schedule to block everything).

### AI in the rules
`check browsers` with no `on app:` means every installed app: the AI judges each against the categories and blocks the ones that match. `uncheck browsers on app:Zen` excuses one app (by name or bundle ID). A no-app `check` never blocks an app just because the AI couldn't be reached.
`check gaming on downloads` makes the yt-dlp guard judge each video against those categories (add `when ...` to limit the hours); `uncheck gaming on downloads` excuses one.

### Covers (element picker)
Use "Pick an element to cover..." (Rules tab, or the Dock icon's menu): move over any app to highlight a part, scroll up/down for a bigger/smaller piece, click to choose, Esc to cancel. In apps that do not expose their parts to macOS (Obsidian and other Electron apps), drag a box instead: the covered area is saved as a position and size within the window. Focus Filter Suite adds a rule such as
`cover app:md.obsidian label "Web viewer" element "AXWebArea" region 0.300,0.100,0.700,0.800`
and draws a solid barrier over that part of the app's window whenever the app is in front. `when ...` limits it to times or downtime.
Adding a cover is instant; removing one waits the Rules delay (like any restricting rule). Needs the Accessibility permission (System Settings > Privacy & Security > Accessibility).
The element is found again by role/identifier/title; if it can't be found the saved region of the window is covered instead.

### `when locked`
`block app:Steam when locked` closes the app during any lock (a timer or a schedule). `downtime` means only a running schedule. The Rules tab now also holds the Lock controls (Lock now, waiting changes, backup, protection) and the Schedules list; the Lock, Schedules and Limits tabs are gone (`limit app:Steam 1h` replaces Limits). The Apps tab stays for script and process-name blocks, which rules can't express.

### `lock` rules (schedules as rules)
`block everything when 22:00-07:00 daily` (or `when downtime`) is a schedule written as a rule: a full-screen lock. `lock …` now means the same as in the browser extension and Pixel app: nothing that loosens can be started (add `pause` to freeze waiting changes too). Old saved `lock` lines are rewritten to `block everything when …` on upgrade. Adding one is instant; removing one waits the Rules delay. Starting a one-off lock is `focuslockctl start 60` or the Dock icon's menu. Old schedules still work and show up in the Rules tab only while any exist. The delay-reduction settings were removed from the window.

### Groups, timed blocks, and checking rules
`group games = app:Steam, app:Discord` names a list; write `group:games` anywhere an app or site goes (`block group:games when weekdays`). Changing or removing a group line waits the Rules delay.
`focuslockctl block group:games for 2h` blocks them from now for a while (it writes `block ... when until 2026-12-10T20:30` and the line removes itself when it runs out). Lock now is `focuslockctl start 60`.
`focuslockctl rules check` reads every rule and says what it does or what is wrong; `focuslockctl rules test app:Steam` says what the rules do to that app right now.

### Scripts as rule targets
`block script:yt-dlp when weekdays` blocks any program whose name or first words contain "yt-dlp" (so `python3 yt-dlp ...` too). Scripts work in groups (`group tools = script:yt-dlp, script:ffmpeg`), with `when`, `when locked`, timed blocks and `lock` rules. At least 3 letters, and not Focus Filter Suite itself.

### Ending a `lock` rule early

The lock screen shows "End early" for a `lock` rule, just as it does for downtime. It starts the Schedules delay; when that has passed the lock stops for the rest of the current window and the rule starts again at its next time. A timer lock (`focuslockctl start`) still cannot be ended early.

### Friction: slow down before you loosen something

End any line with `friction` (before or after a `delay`) and loosening it takes three steps:

```
block app:Steam friction
block app:Discord friction delay 2h
unblock reddit.com when 09:00-17:00 friction
```

Adding a restricting line is still instant. Taking a line with `friction` away (or adding an `allow` / `unblock` /
`uncheck` line that has it) needs (1) a typed reason of at least 10 characters, (2) a 60 second wait, and (3) a second,
confirming ask. The app does this in dialogs: reason, a 60 second countdown, then "Really loosen this?". The daemon
enforces it, so Terminal gets the same: `focuslockctl rules remove <rule> --reason "why"` starts the cool-off and
prints how long to wait; run the same command again after that (within 10 minutes) to go through. After that the
usual delay applies. Your reason is kept in the weekly report.

### Weekly report

**Weekly report...** (Rules tab, or the menu-bar padlock) shows the last 7 days: screen time per day and per app
(against the week before), every request to loosen something with the reasons you gave, how many apps the AI
filter and `check` rules blocked, and anything that looked like tampering. `focuslockctl report` prints the same.
Time is counted from the app in front, so a week of history builds up from when you install this version.

### Menu-bar icon

A small padlock sits in the menu bar: open when nothing is locked, closed during a lock, and with a small clock when a
looser change is waiting out its delay. Its menu shows the
state, opens Focus Filter Suite, starts the element picker, shows the weekly report and lists waiting changes.

### Shared limits, goals, warnings

- `limit group:games 1h` (or `limit app:Steam, app:Discord 1h`) is one pool: the apps' time counts together, and when the
  pool is used up all of them are closed until tomorrow.
- `goal group:games under 5h` is a weekly target for the report. It blocks nothing, so adding and removing it is instant.
  The weekly report shows whether you met it.
- Warnings: a small message in the top-right corner when a limit has 5 minutes (and 1 minute) left, and 5 minutes
  before a `lock` rule starts. Each shows once a day.

### Wi-Fi and place conditions

```
block app:Steam when wifi "Library"
block app:Discord when not wifi "Home"
define campus = near 51.5072 -0.1276 300m
block app:Steam when campus
```

The menu-bar padlock > **Where am I?** shows the Wi-Fi name and coordinates and offers ready-made `define` lines.
The app reads them (macOS only shows a Wi-Fi name to apps allowed to use Location Services, so allow Focus Filter Suite under
System Settings > Privacy & Security > Location Services) and tells the daemon every 30 seconds. If nothing was
reported in the last 10 minutes, or the permission is off, the Wi-Fi/place is *unknown*: `wifi "X"` and `near ...` do
not match, so `not wifi "Home"` does. Write rules so that unknown lands on the strict side.

### The Apps tab is gone

Everything it did is a rule: `block app:com.valve.steam when locked` (closed during any lock), a window as
`block app:Steam when 19:00-22:00 weekdays`, a command as `block script:yt-dlp`, a pause as removing the rule (it waits the
Rules delay, then stays under Paused). **Add app...** in the Rules tab picks an app from a file dialog and writes the line.
Old entries still block until you press **Turn into rules** (Rules tab, "Old Apps list"); the old entries are then removed
once the Apps delay has passed.

### Intent sessions: "what are you here for?"

```
intent app:Discord
intent app:Discord, app:Slack when 20:00-23:00
```

The app is closed as soon as it opens. Focus Filter Suite asks what you want it for (Message someone, Look something up, A specific
task, Just a short break) and for how long (5, 10, 15 or 30 minutes), then opens the app for that long. A minute before the
end a small message appears; when time is up the app is closed and you are asked again ("Your time in X is up"). Your
answers are counted in the **weekly report** (sessions, minutes asked for and the reasons, per app). Adding an `intent`
line is instant, removing it waits the Rules delay. A plain `block` on the same app beats `intent`. Each answer is you
choosing to let yourself in, so it is a prompt for a pause, not a lock. Press **Not now** and it stays closed.
Apps only (a website can't ask). Needs the Focus Filter Suite app running (it is, in the menu bar).

### Strikes

```
block app:Steam when strikes 3 in 1h
block app:Steam when strikes 3        (the window defaults to 1h)
```

Every time Focus Filter Suite closes an app is a strike against it (see the log below; attempts under 20 seconds apart count
once). Once an app has `N` strikes in the window, the line blocks it, and it stays blocked until enough strikes age out of
the window, so `3 in 2h` means up to two more hours. Closing it because of a `strikes` line doesn't add strikes. Use it
next to a softer rule: `block app:Steam when 20:00-23:00` plus `block app:Steam when strikes 3 in 2h`.

### Priority and trial

At the end of a line, in any order with `friction` and `delay`:

```
allow app:Notes priority 5            the highest priority wins before anything else is compared
block app:Steam trial 7d              ends by itself 7 days after it was first seen (3d, 12h, 90m; up to 90 days)
```

`priority` (-100 to 100, default 0) only matters between `block` and `allow` lines. Changing priorities is still judged
by the usual rule: an `allow` is a loosening, so adding one waits. A `trial` line is dropped when its time is over and
moved to the Paused list, so it can be switched back on at once (which starts a new trial). Letting a trial end is the
one way a restricting rule goes away without waiting: use it for things you are *trying*, not for things you want held.

### Protect an app from deletion

```
protect app:Firefox
protect "Visual Studio Code"
```

While the line exists, the daemon makes the app's bundle (in /Applications or ~/Applications) immutable, so it can't be
trashed, moved or edited, and it **can't update itself** either. Name it as its file name (without .app) or its bundle ID;
nothing is guessed. Removing the line waits the Rules delay and then clears the flag. The folder
`Contents/Resources/distribution` is left alone so the Firefox policy Focus Filter Suite writes keeps working. It is checked every
10 seconds. Like every protection here it is friction: root can clear the flag.

### Why was this blocked?

Menu-bar padlock > **Why was this blocked?...** (also in the Rules tab, and `focuslockctl blocks`) shows what is blocked
right now with the rule behind each, and the last 50 times Focus Filter Suite closed an app, with the reason in plain words and the
rule line. It covers apps and commands; a website blocked by the extension leaves no record in the app.

## Staying in force

- Rules, limits and day counters use the time zone the Mac had when Focus Filter Suite first ran. If the Mac's zone changes, the new one is used only after a full day (travel is fine; shifting a window by changing the zone is not). It shows up in the weekly report.
- The Focus Filter Suite app reports in every few seconds. If it stops (quit, unloaded, frozen), the daemon starts it again, and until it is back it counts the apps your limits watch while they run.
- An app named in a rule is recognised by its bundle ID as well as its name, so a renamed copy is still that app.
- An `intent` session only opens as the answer to a question Focus Filter Suite asked after closing the app.

## History, stats, partner password, local AI, setup, import

All of these are in the menu-bar menu.

- **Rule history and undo.** Every change to the rule lines is recorded, including changes that happen when a delay ends. Undo puts the lines back through the normal rules path: putting back something stricter is instant, putting back something looser waits the Rules delay.
- **Stats.** Charts of minutes per day, per app (this week against last), goals met, and what you opened intent apps for.
- **Partner password.** Somebody else sets a password. From then on, any change that loosens Focus Filter Suite (including an uninstall) waits its delay and then waits for the password too; stricter changes never need it. Five wrong tries lock the prompt for ten minutes. "I forgot it" removes the password after a week. The weekly report can be opened as an email draft to your partner (nothing is sent by itself).
- **Local AI model.** Point Focus Filter Suite at Ollama on this Mac (`ollama pull llama3.2`) and every AI check (apps, `check` rules, downloads) uses it, with no API key to delete. Turning it off waits the AI delay.
- **Setup guide.** Opens the first time the app runs and any time from the menu. Each step turns green when it is done.
- **Import from the extension.** Pick a JSON or text export (site lists, or rule lines); Focus Filter Suite shows what it will add and what it left out, then adds plain rule lines. It is one-way: nothing flows back.

## The shared focus-rules file

Focus Filter Suite reads and writes the `focus-rules` v1 file shared with the browser extension and the Pixel app (menu: Import focus-rules.json, Focus-rules gist link, Export focus-rules.json).

- **Reading** is checked entry by entry; anything not understood is ignored and listed. `block` sites become `block site` rules, `downtime` windows become `lock HH:MM-HH:MM daily`, and `apps.mac` blocks become `block app:<bundle id>`. Two things can't be expressed and are left out with a note: blocks on part of a site (`path`) because Focus Filter Suite only blocks whole sites, and website time limits because the Mac can only time apps.
- **Tightening applies at once.** When a later copy of the file no longer has something the file brought in earlier, removing it waits the Rules delay like any other loosening. Rules you wrote yourself are never removed because a file stopped mentioning them, and an older file than the one last imported is refused.
- **A pasted gist link** is read once at paste time and then every half hour while the app runs (https only).
- **Export** writes your sites, downtime and Mac apps. If you choose an existing file, its other entries (the extension's blocks and limits, the Pixel app's `apps.android`) are kept and only `apps.mac` is replaced.

### Chromium browsers and per-browser secrets
Chrome, Brave, Edge, Chromium and Vivaldi can be protected the same way as Firefox (see `docs/extension-heartbeat.md`).
Zen has its own secret, so only a beat from Zen itself turns Zen's guard on. A browser with no heartbeat is closed ~90 s after launch.
The Focus Filter Suite extension (2.76.0 and later, Firefox and Edge) sends that beat once a minute from the port and secret in the policy.

**Edge** installs from the Edge Add-ons website, so an Edge entry has its own ID (32 letters) and the Edge install address
(`https://edge.microsoft.com/extensionwebstorebase/v1/crx`). Paste the extension's Edge Add-ons page address and press Look up, or type
`edge` as the source. An Edge entry goes only to Edge, and Chrome-store entries go only to the other Chromium browsers. For Edge the
app writes Edge's own private-window setting (`InPrivateModeAvailability = 1`, the Chrome name does nothing there) and removes the
Chrome-named one an earlier version left in Edge's file. Only a browser that was given the extension is watched, so protecting Edge
does not close a Chrome that has none. Microsoft only honours a force-install from outside the Edge Add-ons site on a managed Mac, and
a plain personal Mac may ignore the whole policy (untested here); then no beat arrives and Edge is simply left alone.

### The main window
A sidebar with Today, Rules, Protection, History, Backup & sharing and Settings. Settings > Sidebar lets you reorder and hide pages
(drag them in the sidebar, or use the arrows); Settings can't be hidden. Today shows everything waiting out its delay (with Cancel),
what needs attention (the same checks as Protection > Health, including each browser's last check-in), quick actions, and a
getting-started list that disappears by itself once the service is running, a wait is set and there is a first rule.
Rules > New rule... writes a rule from plain choices and shows the text version it produced.
The menu bar has Go (Today to Settings, Cmd-1 to Cmd-5; Settings is also Cmd-,) and Focus (Start Last Session Shift-Cmd-S,
New Rule... Cmd-N, Lock for an Hour... Shift-Cmd-L). The menu-bar menu is just: status, Open Focus Filter Suite, Cover part of an app, a "things need attention" line, and what is waiting.
Protection > Health also lists what Focus Filter Suite can't stop.

### Warnings before things start
A banner (and, if Settings > Warnings says so, a macOS notification) 10 minutes and 1 minute before a lock, limit, downtime or
session starts or ends, in the suite's words: `Locks in 10 m`, `Unlocks in 1 m`, `Downtime in 10 m`, `Downtime ends in 1 m`,
`Limit for Steam reached in 10 m`, `Session deep starts in 10 m`, `Session deep ends in 1 m`. Each shows once.

### Quiet hours (a command)
`quiet 23:00-07:00 daily` (any times and days, like `lock`). While it is in effect nothing that loosens Focus Filter Suite can be started
(removing or pausing a rule, allowing something, shortening a delay ...) and changes that are already waiting stop counting down
(paused, not cancelled). `nolock` keeps only the pause; `nopause` keeps only the refusal. Adding the line is instant, removing it
waits like any other rule (and can't be started during quiet hours themselves). It is separate from `lock`, which is a full-screen lock.
Several `quiet` lines add up. The Protection > Health page shows when it is in effect.

### Staying alive, and noticing when it didn't
- **Three guards.** The daemon, the watchdog and a sentinel (`com.focuslock.sentinel`, run by launchd every 20 s as `focuslockwatchdog --once`)
  each repair the others, so stopping the daemon and the watchdog with one command no longer works: the sentinel puts them back within
  about 20 s. Stopping all three at once (naming all three labels) still works for anyone with admin rights.
- **Gap detection.** The daemon saves a stamp every 10 s. At its next start: the same boot with more than 45 s awake and not running
  means it was held down; a different boot with more than one start in between (read from `last reboot`, best effort) means the Mac
  started without Focus Filter Suite (Safe Mode loads no third-party services). Either is recorded (`focuslockctl log`) and answered with a
  30-minute full lock. A normal restart is only noted. Installs and uninstalls (the stand-down marker) are exempt.
- **What this can't do.** It can't prevent Safe Mode, Recovery or booting from another disk, and an admin can still remove everything.
  For protection that holds against the admin, use MDM with a removal password.

### Adding an extension from its store page
Protection > Browsers: paste the add-on's page address (addons.mozilla.org, the Chrome Web Store or Microsoft Edge Add-ons) and press Look up. For Firefox the app asks
the public AMO API for the add-on ID and uses the "latest" install address, so new versions are picked up. For Chrome the ID comes from the
address and the Web Store is used. Unlisted add-ons have no public page, so those still need the ID and the signed file by hand.

## Arranging, the local model and who checked

- **Arrange this page** (bottom of Today, Rules, Protection > Health and Backup & sharing) moves that page's sections. The sidebar is arranged under Settings.
- With an API key saved, Claude answers whenever the local model is off or broken. Switching checks to the local model (or changing its address or model) then waits the AI delay, and switching back is instant.
- Today warns when the local model is switched on but not running, and shows how many checks it and Claude answered in the last 7 days.

**Local first** (AI, Local model): the local model is asked first and Claude only when it says it is unsure or can't answer. With an API key saved, moving to local first, or from it to local only, waits the AI delay; moving back is instant. The "who checked" card also estimates what the local answers would have cost.

While the local model is on, the menu bar app starts Ollama if it isn't answering (it checks every minute).
