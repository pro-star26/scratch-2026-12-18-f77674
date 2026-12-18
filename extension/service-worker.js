// Edge runs the background as a service worker: the same files, in the same order.
importScripts(
  "clock.js",
  "quiet-core.js",
  "limits-core.js",
  "rules-core.js",
  "rules-text.js",
  "rules-explain.js",
  "rules-edits.js",
  "rules-sync.js",
  "partner-core.js",
  "notify-core.js",
  "rules-share.js",
  "rules-apply.js",
  "background.js",
  "mac-beat.js",
  "pixel-core.js"
);
