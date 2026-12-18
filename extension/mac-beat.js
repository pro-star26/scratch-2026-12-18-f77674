// mac-beat.js — tells FocusLock (the Mac app) that this extension is installed and running.
// FocusLock's browser policy hands the extension a port and a secret through managed storage (nothing secret is in the
// store zip). Once a minute the extension POSTs to http://127.0.0.1:<port>/beat with the secret. If the beats stop while
// the browser is running, FocusLock closes the browser, which is what makes removing or disabling the extension pointless.
// Without FocusLock there is no managed storage, so nothing is sent. Spec: FocusLock docs/extension-heartbeat.md.
(function (root) {
  "use strict";
  var ALARM = "ffs-focuslock-beat";
  var busy = false;

  async function settings() {
    try {
      var managed = await chrome.storage.managed.get("heartbeat");
      var hb = managed && managed.heartbeat;
      if (hb && hb.port && hb.secret) return { port: Number(hb.port) | 0, secret: String(hb.secret) };
    } catch (e) { /* no policy (FocusLock not installed) or no managed storage on this browser */ }
    return null;
  }

  async function send() {
    if (busy) return false;
    busy = true;
    var timer = null;
    try {
      var hb = await settings();
      if (!hb || hb.port < 1) return false;
      var ctl = typeof AbortController === "function" ? new AbortController() : null;
      if (ctl) timer = setTimeout(function () { try { ctl.abort(); } catch (e) { /* ignore */ } }, 8000);
      var r = await fetch("http://127.0.0.1:" + hb.port + "/beat", {
        method: "POST",
        headers: { "X-FocusLock-Secret": hb.secret },
        cache: "no-store",
        signal: ctl ? ctl.signal : undefined,
      });
      var ok = !!(r && (r.ok || r.status === 204));
      note(ok);
      return ok;
    } catch (e) {
      note(false);
      return false;                       // FocusLock not running: nothing to do
    } finally {
      if (timer) clearTimeout(timer);
      busy = false;
    }
  }

  // Protection > This device shows whether the Mac app is hearing from this browser.
  // { ok, at }: at is the last time it answered (or, before it ever did, the first try).
  function note(ok) {
    try {
      chrome.storage.local.get("ffs_mac_beat_v1", function (o) {
        var cur = (o && o.ffs_mac_beat_v1) || null;
        if (ok) chrome.storage.local.set({ ffs_mac_beat_v1: { ok: true, at: Date.now() } });
        else if (!cur || cur.ok) chrome.storage.local.set({ ffs_mac_beat_v1: { ok: false, at: cur ? cur.at : Date.now() } });
      });
    } catch (e) { /* ignore */ }
  }

  function ensureAlarm() {
    try {
      if (!chrome.alarms || !chrome.alarms.get) return;
      chrome.alarms.get(ALARM, function (existing) {
        try { if (!existing) chrome.alarms.create(ALARM, { periodInMinutes: 1 }); } catch (e) { /* ignore */ }
      });
    } catch (e) { /* ignore */ }
  }

  // Registered at load, on every wake of the background (an Edge service worker is started again for each alarm).
  try { if (chrome.alarms && chrome.alarms.onAlarm) chrome.alarms.onAlarm.addListener(function (a) { if (a && a.name === ALARM) send(); }); } catch (e) { /* ignore */ }
  try { if (chrome.runtime.onStartup) chrome.runtime.onStartup.addListener(function () { ensureAlarm(); send(); }); } catch (e) { /* ignore */ }
  try { if (chrome.runtime.onInstalled) chrome.runtime.onInstalled.addListener(function () { ensureAlarm(); send(); }); } catch (e) { /* ignore */ }
  try { if (chrome.storage.managed && chrome.storage.onChanged) chrome.storage.onChanged.addListener(function (c, area) { if (area === "managed") send(); }); } catch (e) { /* ignore */ }

  ensureAlarm();
  send();                                 // when the background starts
  try { setInterval(send, 30 * 1000); } catch (e) { /* ignore */ }   // extra beats while the background stays alive (the alarm covers when it doesn't)

  root.FFS_MAC_BEAT = { send: send, settings: settings };
})(typeof self !== "undefined" ? self : this);
