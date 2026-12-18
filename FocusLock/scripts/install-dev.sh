#!/bin/bash
# DEV install of FocusLock onto THIS Mac. Run it inside a macOS VM first if you can (UTM is free).
set -euo pipefail
cd "$(dirname "$0")/.."

CONFIG="${CONFIG:-debug}"
BIN=".build/$CONFIG"
APP_SRC=".build/app/FocusLock.app"

echo "==> Building ($CONFIG)"
swift build -c "$CONFIG"

echo "==> Packaging FocusLock.app"
bash scripts/make-app.sh "$BIN" .build/app

echo "==> Signing the command-line tool and services"
# The daemon only answers the exact installed app and focuslockctl (it pins their code hashes), so each must carry a
# signature. The FocusLock Local certificate when it exists, otherwise ad-hoc (enough for pinning).
SIGN_ID="-"
if security find-identity -p codesigning 2>/dev/null | grep -q "FocusLock Local"; then SIGN_ID="FocusLock Local"; fi
for tool in focuslockctl focuslockd focuslockwatchdog; do
  codesign --force --sign "$SIGN_ID" --identifier "com.focuslock.$tool" "$BIN/$tool"
done

echo "==> Stopping any running copy (needs sudo for the system services)"
# A previous install may have its files locked (immutable) and a watchdog that restores them.
# Order: unlock the files, tell both services to stand down, then stop them.
sudo chflags -R noschg /Applications/FocusLock.app /usr/local/libexec/focuslockd /usr/local/libexec/focuslockwatchdog \
  /usr/local/bin/focuslockctl /Library/LaunchDaemons/com.focuslock.daemon.plist \
  /Library/LaunchDaemons/com.focuslock.watchdog.plist /Library/LaunchDaemons/com.focuslock.sentinel.plist \
  /Library/LaunchAgents/com.focuslock.app.plist \
  /var/db/focuslock/guard /private/etc/hosts 2>/dev/null || true
sudo mkdir -p /var/db/focuslock
sudo chmod 700 /var/db/focuslock
sudo rm -rf /var/db/focuslock/guard          # old backups would be restored over the new build
sudo mkdir -p /var/db/focuslock/guard
sudo chmod 700 /var/db/focuslock/guard
sudo touch /var/db/focuslock/guard/standdown.flag   # "stand down" marker, valid for 2 minutes
sudo touch /var/db/focuslock/guard/UNINSTALLING     # the same marker under its old name, so a still-running OLD build stands down for this
                                                    # one upgrade (delete this line after the first install of this version)
launchctl bootout "gui/$(id -u)" /Library/LaunchAgents/com.focuslock.app.plist 2>/dev/null || true
sudo launchctl bootout system /Library/LaunchDaemons/com.focuslock.sentinel.plist 2>/dev/null || true
sudo launchctl bootout system /Library/LaunchDaemons/com.focuslock.watchdog.plist 2>/dev/null || true
sudo launchctl bootout system /Library/LaunchDaemons/com.focuslock.daemon.plist 2>/dev/null || true

echo "==> Installing"
sudo mkdir -p /usr/local/libexec /usr/local/bin
sudo install -m 755 -o root -g wheel "$BIN/focuslockd"         /usr/local/libexec/focuslockd
sudo install -m 755 -o root -g wheel "$BIN/focuslockwatchdog"  /usr/local/libexec/focuslockwatchdog
sudo install -m 755 -o root -g wheel "$BIN/focuslockctl"       /usr/local/bin/focuslockctl
sudo rm -f /usr/local/libexec/focuslock-app            # old location from the first version
sudo rm -rf /Applications/FocusLock.app
sudo ditto "$APP_SRC" /Applications/FocusLock.app
sudo chown -R root:wheel /Applications/FocusLock.app
sudo install -m 644 -o root -g wheel launchd/com.focuslock.daemon.plist   /Library/LaunchDaemons/
sudo install -m 644 -o root -g wheel launchd/com.focuslock.watchdog.plist /Library/LaunchDaemons/
sudo install -m 644 -o root -g wheel launchd/com.focuslock.sentinel.plist /Library/LaunchDaemons/
sudo install -m 644 -o root -g wheel launchd/com.focuslock.app.plist      /Library/LaunchAgents/

echo "==> Starting daemon and watchdog"
sudo launchctl bootstrap system /Library/LaunchDaemons/com.focuslock.daemon.plist
sudo launchctl bootstrap system /Library/LaunchDaemons/com.focuslock.watchdog.plist
sudo launchctl bootstrap system /Library/LaunchDaemons/com.focuslock.sentinel.plist
sleep 1
sudo rm -f /var/db/focuslock/guard/standdown.flag /var/db/focuslock/guard/UNINSTALLING   # protection is live from here on
sleep 3
echo "    backups for self-repair: $(sudo ls /var/db/focuslock/guard | wc -l | tr -d ' ') items"

echo "==> Starting app for $(whoami)"
launchctl bootstrap "gui/$(id -u)" /Library/LaunchAgents/com.focuslock.app.plist

cat <<'EOF'

Installed. FocusLock is in your Dock and in /Applications.

Open the settings window:   click FocusLock in the Dock (or open it from /Applications)
                            (or open FocusLock from Applications / Spotlight)

Command line still works:
  focuslockctl status
  focuslockctl start 1            # a 1-minute lock

Proper removal (waits for the delay, not while locked):  focuslockctl uninstall
   or Open FocusLock > Lock tab > Uninstall FocusLock...
See what the protection did:                              focuslockctl log
EOF
