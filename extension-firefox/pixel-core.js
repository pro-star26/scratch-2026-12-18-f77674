// pixel-core.js — talks to the Focus Filter Suite app on the same Android phone (Pixel app 0.49.0+).
// Spec: EXTENSION-HEARTBEAT-SPEC.md. Only runs on Android (Firefox and Edge), and only once a pairing token is saved.
//  1. Heartbeat: POST /heartbeat every 5 s so the app knows this extension is running (and allowed in private windows).
//  2. Backup: PUT /rules (the shared focus-rules file) after every rule change and every 5 minutes.
//  3. Restore: before the first PUT, GET /rules and add any committed rule this device is missing.
// The app listens on 127.0.0.1 ports 47831-47835 and wants the header X-Focus-Token.
// There is deliberately no switch to pause any of this: stopping the extension is what the app notices.
(function (root) {
  "use strict";
  var PORTS = [47831, 47832, 47833, 47834, 47835];
  var TOKEN_KEY = "ffs_pixel_token", STATE_KEY = "ffs_pixel_state", SYNCED_KEY = "ffs_pixel_synced", APPS_KEY = "ffs_pixel_apps_v1";
  var port = null, ready = false, android = null, tokenAtStart = "", restoring = false;
  var lastBeat = 0, lastGetTry = 0, lastPut = 0, lastPutBody = "", putTimer = null, wrong = false;

  function ver() { try { return chrome.runtime.getManifest().version; } catch (e) { return "0"; } }
  async function isAndroid() {
    if (android !== null) return android;
    try { var p = await chrome.runtime.getPlatformInfo(); android = !!(p && p.os === "android"); } catch (e) { android = false; }
    return android;
  }
  async function getToken() { try { return String(((await chrome.storage.local.get(TOKEN_KEY))[TOKEN_KEY]) || "").trim(); } catch (e) { return ""; } }
  async function setState(patch) {
    try {
      var cur = ((await chrome.storage.local.get(STATE_KEY))[STATE_KEY]) || {};
      await chrome.storage.local.set({ [STATE_KEY]: Object.assign({}, cur, patch, { at: Date.now() }) });
    } catch (e) { /* ignore */ }
  }

  // One request. Tries the remembered port first, then the others. Returns { status, json } or null when nothing answers.
  async function req(method, path, body, token) {
    var order = port ? [port].concat(PORTS.filter(function (p) { return p !== port; })) : PORTS;
    for (var i = 0; i < order.length; i++) {
      var ctl = typeof AbortController !== "undefined" ? new AbortController() : null;
      var timer = ctl ? setTimeout(function () { ctl.abort(); }, 2500) : null;
      try {
        var init = { method: method, headers: { "X-Focus-Token": token, "Content-Type": "application/json" } };
        if (body !== undefined) init.body = typeof body === "string" ? body : JSON.stringify(body);
        if (ctl) init.signal = ctl.signal;
        var r = await fetch("http://127.0.0.1:" + order[i] + path, init);
        port = order[i];
        var json = null;
        try { json = await r.json(); } catch (e) { /* no body */ }
        return { status: r.status, json: json };
      } catch (e) { /* try the next port */ }
      finally { if (timer) clearTimeout(timer); }
    }
    port = null;
    return null;
  }

  async function privateAllowed() {
    try {
      return await new Promise(function (res) {
        try { var p = chrome.extension.isAllowedIncognitoAccess(res); if (p && p.then) p.then(res, function () { res(false); }); } catch (e) { res(false); }
      });
    } catch (e) { return false; }
  }
  async function browserVersion() {
    try { var b = (root.browser || chrome).runtime.getBrowserInfo; if (b) { var i = await (root.browser || chrome).runtime.getBrowserInfo(); return String(i.version || ""); } } catch (e) { /* ignore */ }
    return "";
  }

  async function beat(force) {
    if (!(await isAndroid())) return;
    var tok = await getToken();
    if (!tok) return;
    var now = Date.now();
    if (!force && now - lastBeat < 3000) return;
    lastBeat = now;
    var r = await req("POST", "/heartbeat", { v: 1, extVersion: ver(), browserVersion: await browserVersion(), privateAllowed: await privateAllowed() }, tok);
    if (!r) { await setState({ link: "unreachable" }); return; }
    if (r.status === 401) { wrong = true; await setState({ link: "wrong-token" }); return; }
    if (r.status === 200) { wrong = false; await setState({ link: "ok", channel: (r.json && r.json.channel) || "" }); }
  }

  async function localLines() {
    var s = await getSettings();
    return { settings: s, lines: (s.sites && s.sites.rules && s.sites.rules.lines) || [] };
  }

  // Restore: add every committed rule this device doesn't have yet (additions only, so this can never loosen anything).
  async function restore(tok) {
    if (restoring) return;
    restoring = true;
    try {
      lastGetTry = Date.now();
      var r = await req("GET", "/rules", undefined, tok);
      if (!r) { await setState({ link: "unreachable" }); return; }
      if (r.status === 401) { wrong = true; await setState({ link: "wrong-token" }); return; }
      if (r.status === 200 && r.json) {
        var parsed = root.FFSShare.fromShared(r.json);
        if (parsed.error) { await setState({ rules: "The app's backup couldn't be read: " + parsed.error }); return; }
        var cur = await localLines();
        var have = {};
        cur.lines.forEach(function (l) { have[String(l).trim().replace(/^#+\s*/, "")] = 1; });
        var add = parsed.lines.filter(function (l) { return !have[l]; });
        if (add.length) {
          var s = cur.settings;
          s.sites = s.sites || {};
          s.sites.rules = Object.assign({ delaySeconds: 0 }, s.sites.rules, { lines: cur.lines.concat(add), migrated: true });
          await chrome.storage.sync.set({ sites: s.sites });
        }
        try { await chrome.storage.local.set({ [APPS_KEY]: (r.json.apps && typeof r.json.apps === "object") ? r.json.apps : {} }); } catch (e) { /* ignore */ }
        await setState({ link: "ok", restored: add.length, rules: add.length ? "Restored " + add.length + " rule(s) from the app's backup." : "" });
      } else if (r.status !== 404) { return; }
      await chrome.storage.local.set({ [SYNCED_KEY]: tok });
      ready = true;
      await putRules(true);
    } finally { restoring = false; }
  }

  async function putRules(force) {
    if (!ready) return;
    var tok = await getToken();
    if (!tok || !(await isAndroid())) return;
    var cur = await localLines();
    // the LIVE rules, not the ones that will apply after a waiting change: the app must never hear of a loosening early
    var effective = cur.lines.map(function (l) { return String(l).trim(); }).filter(function (l) { return l && l[0] !== "#"; });
    var apps = {};
    try { apps = ((await chrome.storage.local.get(APPS_KEY))[APPS_KEY]) || {}; } catch (e) { /* ignore */ }
    var body = root.FFSShare.toShared(effective, root.FFSRulesText, { by: "focus-filter-suite " + ver(), apps: apps });
    var key = JSON.stringify(Object.assign({}, body, { generatedAt: "" }));
    var now = Date.now();
    if (!force && key === lastPutBody && now - lastPut < 5 * 60000) return;
    var r = await req("PUT", "/rules", body, tok);
    if (!r) { await setState({ link: "unreachable" }); return; }
    if (r.status === 401) { wrong = true; await setState({ link: "wrong-token" }); return; }
    if (r.status === 400) { lastPutBody = key; lastPut = now; await setState({ rules: "The app refused the rules file (400)." }); return; } // don't retry in a loop
    if (r.status === 200) {
      lastPutBody = key; lastPut = now;
      var j = r.json || {};
      await setState({ link: "ok", rules: j.committed === false ? "Backed up. A loosening is waiting in the app until " + (j.dueAt ? new Date(j.dueAt).toLocaleString() : "its delay ends") + "." : "Backed up in the app.", committed: j.committed !== false, dueAt: j.dueAt || 0 });
    }
  }

  async function needsRestore(tok) {
    var synced = ((await chrome.storage.local.get(SYNCED_KEY))[SYNCED_KEY]) || "";
    if (synced !== tok) return true;
    return (await localLines()).lines.length === 0;
  }

  // Called every few seconds (timer, alarm and page pings): heartbeat, then restore/backup as needed.
  async function tick() {
    try {
      if (!(await isAndroid())) return { active: false };
      var tok = await getToken();
      if (!tok) return { active: false };
      if (tok !== tokenAtStart) { tokenAtStart = tok; ready = false; wrong = false; lastGetTry = 0; lastPutBody = ""; }
      await beat(false);
      if (wrong) return { active: true };
      if (!ready) {
        if (await needsRestore(tok)) {
          if (Date.now() - lastGetTry >= 10000) await restore(tok);
        } else { ready = true; }
      }
      if (ready && Date.now() - lastPut >= 5 * 60000) await putRules(false);
      return { active: true };
    } catch (e) { return { active: true, error: String(e && e.message || e) }; }
  }

  function schedulePut() {
    if (putTimer) clearTimeout(putTimer);
    putTimer = setTimeout(function () { putTimer = null; putRules(false); }, 1500);
  }

  function init() {
    try {
      chrome.storage.onChanged.addListener(function (changes, area) {
        if (area === "sync" && changes.sites) { schedulePut(); beat(true); }
        if (area === "local" && changes[TOKEN_KEY]) { ready = false; wrong = false; tick(); beat(true); }
      });
    } catch (e) { /* ignore */ }
    try {
      if (chrome.alarms && chrome.alarms.create) {
        chrome.alarms.create("ffs-pixel", { periodInMinutes: 1 });
        chrome.alarms.onAlarm.addListener(function (a) { if (a && a.name === "ffs-pixel") tick(); });
      }
    } catch (e) { /* ignore */ }
    try { if (typeof setInterval === "function") setInterval(tick, 5000); } catch (e) { /* ignore */ }
    tick();
  }

  root.FFSPixel = { tick: tick, beat: beat, init: init, _state: function () { return { ready: ready, port: port, wrong: wrong }; }, KEYS: { TOKEN_KEY: TOKEN_KEY, STATE_KEY: STATE_KEY } };
  init();
})(typeof self !== "undefined" ? self : this);
