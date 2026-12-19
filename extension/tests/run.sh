#!/bin/bash
# Runs every extension check with JavaScriptCore's jsc (no Node needed). From anywhere:  extension/tests/run.sh
# The rule-language check reads every case file in suite-tests/rules/ (SUITE-SPEC.md §9), not only the extension's.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
J=/System/Library/Frameworks/JavaScriptCore.framework/Versions/Current/Helpers/jsc
EXT="$ROOT/extension"
bad=0
run() { local name="$1"; shift; local out; out="$("$J" "$EXT/tests/$name" -- "$@" 2>&1)"; echo "$name: ${out##*$'\n'}"; if ! grep -q " 0 failed$" <<<"$out"; then echo "$out"; bad=1; fi; }
run suite-test.js "$EXT"
run guard-test.js "$EXT"
run look-test.js "$EXT"
run check-test.js "$EXT"
run session-test.js "$EXT"
run partner-test.js "$EXT"
run icons-test.js "$EXT" "$ROOT"/design/icons/*.svg
shopt -s nullglob
run rules-test.js "$EXT" "$ROOT"/suite-tests/rules/*.json
exit $bad
