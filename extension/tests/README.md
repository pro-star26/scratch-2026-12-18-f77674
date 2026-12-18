# Tests (not shipped)

Small harnesses for JavaScriptCore's `jsc` (no Node needed). Run from the repo root:

```bash
J=/System/Library/Frameworks/JavaScriptCore.framework/Versions/Current/Helpers/jsc
$J extension/tests/suite-test.js -- extension
$J extension/tests/guard-test.js -- extension
```

`scripts/build-extensions.sh` leaves this folder out of both builds.
