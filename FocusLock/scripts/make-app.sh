#!/bin/bash
# Wraps the built FocusLockApp executable into FocusLock.app (an app you can open from Applications).
#   scripts/make-app.sh [build-dir] [output-dir]
# Defaults: .build/debug  and  .build/app
set -euo pipefail
cd "$(dirname "$0")/.."

BIN="${1:-.build/debug}"
OUT="${2:-.build/app}"
APP="$OUT/FocusLock.app"

if [ ! -f "$BIN/FocusLockApp" ]; then
  echo "error: $BIN/FocusLockApp not found. Run 'swift build' first." >&2
  exit 1
fi

rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$BIN/FocusLockApp" "$APP/Contents/MacOS/FocusLockApp"
cp Resources/Info.plist "$APP/Contents/Info.plist"
cp Resources/AppIcon.icns "$APP/Contents/Resources/AppIcon.icns"

# Sign with the local certificate from scripts/make-signing-cert.sh when it exists: the signature then stays the
# same after every rebuild, so macOS keeps the Accessibility permission. Otherwise an ad-hoc signature (no
# developer account needed), which changes with every build.
if security find-identity -p codesigning 2>/dev/null | grep -q "FocusLock Local"; then
  if codesign --force --sign "FocusLock Local" "$APP"; then
    echo "==> Signed with FocusLock Local: the Accessibility permission carries over from the last signed build."
  else
    echo "WARNING: signing with FocusLock Local failed (see above). You will have to give the Accessibility permission again." >&2
    codesign --force --sign - "$APP" >/dev/null 2>&1 || echo "note: could not sign the app; it may still run." >&2
  fi
else
  codesign --force --sign - "$APP" >/dev/null 2>&1 || echo "note: could not ad-hoc sign the app; it may still run." >&2
  echo "WARNING: no FocusLock Local certificate, so macOS will forget the Accessibility permission. Run once: bash scripts/make-signing-cert.sh" >&2
fi

echo "Built $APP"
