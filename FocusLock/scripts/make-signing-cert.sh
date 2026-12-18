#!/bin/bash
# Makes a local code-signing certificate called "FocusLock Local" so rebuilt copies of FocusLock keep the
# Accessibility permission. Run once. Nothing leaves your Mac.
set -euo pipefail
if security find-identity -p codesigning 2>/dev/null | grep -q "FocusLock Local"; then
  echo "The FocusLock Local certificate already exists."
  exit 0
fi
DIR="$(mktemp -d)"
trap 'rm -rf "$DIR"' EXIT
cat > "$DIR/cert.cnf" <<'CNF'
[req]
distinguished_name = dn
x509_extensions = ext
prompt = no
[dn]
CN = FocusLock Local
[ext]
keyUsage = critical, digitalSignature
extendedKeyUsage = critical, codeSigning
basicConstraints = critical, CA:false
CNF
# The system openssl: a Homebrew one writes a file the macOS keychain cannot read.
/usr/bin/openssl req -x509 -newkey rsa:2048 -nodes -keyout "$DIR/key.pem" -out "$DIR/cert.pem" -days 3650 -config "$DIR/cert.cnf" >/dev/null 2>&1
/usr/bin/openssl pkcs12 -export -inkey "$DIR/key.pem" -in "$DIR/cert.pem" -out "$DIR/cert.p12" -passout pass:focuslock >/dev/null 2>&1
security import "$DIR/cert.p12" -k "$HOME/Library/Keychains/login.keychain-db" -P focuslock -T /usr/bin/codesign >/dev/null
security add-trusted-cert -r trustRoot -p codeSign -k "$HOME/Library/Keychains/login.keychain-db" "$DIR/cert.pem" 2>/dev/null || true
echo "Done. Rebuild the app (bash scripts/make-app.sh ... or scripts/install-dev.sh), then give it the Accessibility permission once."
