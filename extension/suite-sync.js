// suite-sync.js — background half of SUITE-SPEC.md §5-6: settings.json, device-<id>.json and lock.json in the same
// private gist as rules.txt. Runs in the background after background.js (it uses GIST_KEY, gistHeaders, getSettings,
// setSettings and deviceId from there). The merge rules themselves are in suite-core.js.
//
//  * settings.json: delays merge stricter-wins (a longer delay applies at once, a shorter one is queued behind the
//    current delay like any loosening); other settings last writer wins, except a change that weakens protection
//    (messages to your partner switched off or redirected), which also waits out the delay, and the partner lock,
//    which another device can switch on but never off. The token, gist id, API key and AI setup never leave the device.
//  * device-<id>.json: this browser's state, written every 5 minutes and whenever it changes.
//  * lock.json: "Lock everywhere". A lock this device hasn't applied, ending in the future, starts at once. It can't
//    be ended early: deleting the file or writing a shorter lock changes nothing here.
(function (root) {
  "use strict";
  var S = root.FFSSuite;
  var BASE_KEY = "ffs_suite_base_v1";        // { delays, settings } agreed with the gist last time
  var STATUS_KEY = "ffs_suite_status_v1";    // { at, ok, msg }
  var DEVICES_KEY = "ffs_devices_v1";        // { at, list: [parsed device files] } for Today > All devices
  var TOUCH_KEY = "ffs_suite_touched_v1";    // { key: ms } when this device last changed each shared setting
  var WAIT_KEY = "ffs_suite_wait_v1";        // [{ key, value, applyAt }] weakening settings from another device
  var OUT_LOCK_KEY = "ffs_lock_out_v1";      // a lock made here that still has to be written to the gist
  var DEV_WRITE_KEY = "ffs_device_written_v1"; // { sig, at } of the last device file written
  var NAME_KEY = "ffs_device_name";
  var SETTINGS_FILE = "settings.json", LOCK_FILE = "lock.json";
  var DEVICE_EVERY_MS = 5 * 60000;
  var busy = false, again = false, applying = 0, timer = null;
  // approvals typed here for other devices' requests, waiting to be written; and the other devices' requests, for the UI
  var OUTBOX_KEY = "ffs_partner_outbox_v1", OTHERS_REQ_KEY = "ffs_partner_requests_v1";
  function changeText(p) {
    var v = typeof p.value === "string" ? p.value : JSON.stringify(p.value);
    return String(p.list === "rulesLine" ? (p.action === "remove" ? "Remove: " : "Add: ") + v : (p.list || "change") + " " + (p.action || "") + " " + v).slice(0, 300);
  }

  function local(keys) { return chrome.storage.local.get(keys); }
  async function setStatus(ok, msg) { try { await chrome.storage.local.set({ [STATUS_KEY]: { at: Date.now(), ok: ok, msg: msg } }); } catch (e) { /* ignore */ } }

  // ---------- this device ----------
  var OS = { mac: "Mac", win: "Windows", android: "Android", linux: "Linux", cros: "ChromeOS", openbsd: "OpenBSD" };
  async function deviceName() {
    var n = (await local(NAME_KEY))[NAME_KEY];
    if (typeof n === "string" && n.trim()) return n.trim().slice(0, 60);
    var os = "";
    try { var p = await chrome.runtime.getPlatformInfo(); os = OS[p.os] || p.os || ""; } catch (e) { /* ignore */ }
    var b = (root.FFS_BROWSER && root.FFS_BROWSER.words.name) || "Browser";
    return os ? b + " on " + os : b;
  }
  async function myState(now) {
    var settings = await getSettings();
    var L = await local([S.LOCK_KEY, "ffs_intent", "ffs_protection_v1", "ffs_history_v1", S.FOCUS_LOG_KEY]);
    var until = S.lockedUntil(L[S.LOCK_KEY], now);
    var lines = (settings.sites && settings.sites.rules && settings.sites.rules.lines) || [];
    var downtime = false;
    try { var rules = FFSRulesText.parsedRules(lines); downtime = FFSRulesText.downtimeActive(rules, { now: now, host: "", path: "/", sleepActive: false, usageSeconds: function () { return 0; } }); } catch (e) { downtime = false; }
    var sess = L.ffs_intent, end = sess ? Math.min(sess.until || 0, sess.endAt || Infinity) : 0;
    var prot = L.ffs_protection_v1 && L.ffs_protection_v1.state === "warn" ? "warn" : "ok";
    var v = chrome.runtime.getManifest().version;
    return {
      id: await deviceId(), name: await deviceName(), kind: (root.FFS_BROWSER && root.FFS_BROWSER.words.kind) || "chrome",
      app: "Focus Filter Suite " + v, locked: !!until, lockUntil: until || null, reason: until ? (L[S.LOCK_KEY].reason || "") : "",
      downtime: !!downtime, protection: prot, focusSession: sess && sess.topic && end > now ? end : null,
      days: S.myDays(L.ffs_history_v1 || {}, L[S.FOCUS_LOG_KEY] || [], now)
    };
  }

  // ---------- shared settings: read and apply on this device ----------
  async function localSettings() {
    var L = await local(["ffs_ui_v1", "ffs_quick_v1"]);
    var Y = await chrome.storage.sync.get(["notify", "partner"]);
    var ui = L.ffs_ui_v1 || {};
    var out = {
      theme: ui.theme === "light" || ui.theme === "dark" ? ui.theme : "system",
      accent: FFSLook.nearestAccent(ui.accent, ui.custom)
    };
    if (Array.isArray(L.ffs_quick_v1)) out.quickActions = L.ffs_quick_v1.slice(0, 20);
    var n = Y.notify;
    out.notify = n && typeof n === "object" ? { on: !!n.on, kind: n.kind || "ntfy", url: String(n.url || ""), weekly: !!n.weekly } : { on: false, kind: "ntfy", url: "", weekly: false };
    if (Y.partner && Y.partner.hash) out.partner = { on: !!Y.partner.on, hash: Y.partner.hash, salt: Y.partner.salt, fallbackDays: Number(Y.partner.fallbackDays) || 0 };
    return out;
  }
  async function applySetting(k, v) {
    applying = Date.now() + 3000;
    if (k === "theme" || k === "accent") {
      var ui = (await local("ffs_ui_v1")).ffs_ui_v1 || {};
      if (k === "theme") ui.theme = v === "light" || v === "dark" ? v : "system";
      // an accent from another device (an older one may send a colour of its own) becomes one of the five choices
      if (k === "accent") { ui.accent = FFSLook.nearestAccent(v); delete ui.custom; }
      await chrome.storage.local.set({ ffs_ui_v1: ui });
    } else if (k === "quickActions") {
      if (Array.isArray(v)) await chrome.storage.local.set({ ffs_quick_v1: v.filter(function (x) { return typeof x === "string"; }).slice(0, 20) });
    } else if (k === "notify") {
      var cur = (await chrome.storage.sync.get("notify")).notify || {};
      var url = v && FFSNotify.validUrl(v.url);
      await chrome.storage.sync.set({ notify: Object.assign({}, cur, { on: !!(v && v.on && url), kind: v && v.kind === "webhook" ? "webhook" : "ntfy", url: url || "", weekly: !!(v && v.weekly) }) });
    } else if (k === "partner") {
      if (v && v.on && /^[0-9a-f]{16,}$/.test(String(v.hash)) && /^[0-9a-f]{16,}$/.test(String(v.salt))) {
        var p = (await chrome.storage.sync.get("partner")).partner || {};
        await chrome.storage.sync.set({ partner: Object.assign({}, p, { on: true, hash: v.hash, salt: v.salt, fallbackDays: Number(v.fallbackDays) || 0 }) });
      }
    }
  }
  // Weakening settings from another device wait out the delay here; then they apply (if still wanted).
  async function applyDueWaits(now) {
    var w = (await local(WAIT_KEY))[WAIT_KEY] || [];
    if (!w.length) return;
    if (S.lockedNow(now)) return;
    var due = w.filter(function (x) { return x.applyAt <= now; });
    if (!due.length) return;
    for (var i = 0; i < due.length; i++) await applySetting(due[i].key, due[i].value);
    await chrome.storage.local.set({ [WAIT_KEY]: w.filter(function (x) { return x.applyAt > now; }) });
  }

  // A running lock can't be ended by deleting or shortening its record in storage (developer tools): put it back.
  try {
    chrome.storage.onChanged.addListener(function (ch, area) {
      if (area !== "local" || !ch[S.LOCK_KEY]) return;
      var o = ch[S.LOCK_KEY].oldValue, n = ch[S.LOCK_KEY].newValue, now = Date.now();
      var was = S.lockedUntil(o, now), is = S.lockedUntil(n, now);
      if (was && is < was) chrome.storage.local.set({ [S.LOCK_KEY]: Object.assign({}, o, { applied: ((n && n.applied) || []).concat(o.applied || []).slice(-50) }) });
    });
  } catch (e) { /* ignore */ }

  // When did this device last change a shared setting? (last writer wins needs it)
  try {
    chrome.storage.onChanged.addListener(function (ch, area) {
      if (Date.now() < applying) return;
      var t = {};
      if (area === "local" && ch.ffs_ui_v1) {
        var o = ch.ffs_ui_v1.oldValue || {}, n = ch.ffs_ui_v1.newValue || {};
        if (o.theme !== n.theme) t.theme = 1;
        if (o.accent !== n.accent) t.accent = 1;
      }
      if (area === "local" && ch.ffs_quick_v1) t.quickActions = 1;
      if (area === "sync" && ch.notify) t.notify = 1;
      if (area === "sync" && ch.partner) t.partner = 1;
      if (area === "sync" && ch.sites) {
        var a = ch.sites.oldValue && ch.sites.oldValue.rules, b = ch.sites.newValue && ch.sites.newValue.rules;
        if ((a && a.delaySeconds) !== (b && b.delaySeconds)) schedule();
      }
      var keys = Object.keys(t);
      if (!keys.length) return;
      local(TOUCH_KEY).then(function (o2) {
        var cur = o2[TOUCH_KEY] || {}, now = Date.now();
        keys.forEach(function (k) { cur[k] = now; });
        return chrome.storage.local.set({ [TOUCH_KEY]: cur });
      }).then(schedule, function () { /* ignore */ });
      // A change to these settings (except the partner lock, which is tighten-only) lifts the "waiting" copy.
      local(WAIT_KEY).then(function (o3) {
        var w = (o3[WAIT_KEY] || []).filter(function (x) { return !t[x.key]; });
        return chrome.storage.local.set({ [WAIT_KEY]: w });
      }).catch(function () { /* ignore */ });
    });
  } catch (e) { /* ignore */ }

  // ---------- one round with the gist ----------
  function fileText(data, name) {
    var f = data && data.files && data.files[name];
    if (!f) return Promise.resolve(null);
    if (f.truncated && f.raw_url) return fetch(f.raw_url, { cache: "no-store", credentials: "omit" }).then(function (r) { return r.ok ? r.text() : null; });
    return Promise.resolve(typeof f.content === "string" ? f.content : null);
  }

  async function sync(force) {
    if (busy) { again = true; return { ok: false, msg: "Already syncing." }; }
    busy = true;
    try {
      var now = Date.now();
      await applyDueWaits(now);
      var st = await local([GIST_KEY, BASE_KEY, TOUCH_KEY, WAIT_KEY, OUT_LOCK_KEY, DEV_WRITE_KEY, S.LOCK_KEY]);
      var cfg = st[GIST_KEY] || {};
      if (!cfg.token || !cfg.id) return { ok: false, msg: "Sync isn't set up." };
      if (!force && cfg.auto === false) return { ok: false, msg: "Automatic sync is off." };
      var url = "https://api.github.com/gists/" + encodeURIComponent(cfg.id);
      var resp;
      try { resp = await fetch(url, { headers: gistHeaders(cfg), cache: "no-store", credentials: "omit" }); }
      catch (e) { await setStatus(false, "Couldn't reach GitHub."); return { ok: false, msg: "Couldn't reach GitHub." }; }
      if (!resp.ok) { var m0 = "GitHub said HTTP " + resp.status; await setStatus(false, m0); return { ok: false, msg: m0 }; }
      var data = await resp.json();
      var write = {}, notes = [];
      now = Date.now();

      // ---- lock.json: apply one we haven't applied yet
      var remoteLock = S.parseLock(await fileText(data, LOCK_FILE));
      var lockState = st[S.LOCK_KEY] || null;
      var nextLock = S.applyLock(lockState, remoteLock, now);
      if (nextLock) {
        lockState = nextLock;
        await chrome.storage.local.set({ [S.LOCK_KEY]: nextLock });
        notes.push("locked until " + FFSFormat.when(nextLock.until) + " by another device");
        // a session this browser knows by name starts too (SUITE-SPEC §9); others stay a plain lock
        if (remoteLock.session && typeof root.ffsSessionStart === "function") { try { await root.ffsSessionStart(remoteLock.session.name); } catch (e) { /* the lock already holds */ } }
        try { FFSNotify.notify("settings", "Locked everywhere", "Locked until " + new Date(nextLock.until).toLocaleString() + (nextLock.reason ? " (" + nextLock.reason + ")" : "") + "."); } catch (e) { /* courtesy */ }
      }
      var out = st[OUT_LOCK_KEY];
      if (out && out.id) {
        // ours goes in unless the gist already has a lock that lasts longer (a lock never shortens another)
        if (!remoteLock || remoteLock.id === out.id || !(remoteLock.until >= out.until)) write[LOCK_FILE] = { content: S.lockFile(out) };
      }

      // ---- settings.json
      var parsed = S.parseSettingsFile(await fileText(data, SETTINGS_FILE) || "{}");
      var remote = parsed.error ? { delays: {}, settings: {}, updatedAt: null } : parsed;
      if (parsed.error && data.files && data.files[SETTINGS_FILE]) notes.push("settings.json ignored: " + parsed.error);
      var base = st[BASE_KEY] || null;
      var settings = await getSettings();
      var D = Number(settings.sites && settings.sites.rules && settings.sites.rules.delaySeconds) || 0;
      var mine = {};
      S.OWN_GROUPS.forEach(function (g) { mine[g] = Math.round(D / 60 * 100) / 100; });
      var dm = S.mergeDelays(base && base.delays, mine, remote.delays);
      var myS = await localSettings();
      var sm = S.mergeSettings(base && base.settings, myS, remote.settings, S.SETTING_RULES, st[TOUCH_KEY] || {}, remote.updatedAt, now);
      var locked = S.lockedNow(now) || (function () {
        try { return FFSRulesText.lockActive(FFSRulesText.parsedRules(settings.sites.rules.lines || []), { host: "", path: "/", now: now, sleepActive: false, usageSeconds: function () { return 0; } }); } catch (e) { return false; }
      })();
      var loosens = dm.lower !== null || Object.keys(sm.later).length > 0;
      if (loosens && locked) {
        notes.push("a loosening from another device waits until the lock ends");
      } else {
        if (dm.raise !== null) {
          settings.sites.rules.delaySeconds = Math.round(dm.raise * 60);
          await setSettings({ sites: settings.sites });
          notes.push("delay raised to " + dm.raise + " min by another device");
        }
        if (dm.lower !== null) {
          var secs = Math.round(dm.lower * 60);
          var pend = settings.pending || [];
          var has = pend.some(function (p) { return p.site === "rules" && p.list === "delay" && p.value === secs; });
          if (!has) {
            var item = { id: S.uuid(), site: "rules", list: "delay", action: "set", value: secs, reason: "from another device", frictionSeconds: 0,
              applyAt: now + D * 1000, startAt: now, durationMs: D * 1000 };
            pend = pend.filter(function (p) { return !(p.site === "rules" && p.list === "delay" && p.reason === "from another device"); }).concat([item]);
            FFSRulesText.applyPauses(pend, settings.sites.rules.lines);
            await setSettings({ pending: pend });
            notes.push("a shorter delay from another device waits " + Math.round(D / 60) + " min");
          }
        }
        var ks = Object.keys(sm.now);
        for (var i = 0; i < ks.length; i++) await applySetting(ks[i], sm.now[ks[i]]);
        var later = Object.keys(sm.later);
        if (later.length) {
          var waits = (st[WAIT_KEY] || []).filter(function (x) { return later.indexOf(x.key) === -1; });
          later.forEach(function (k) { waits.push({ key: k, value: sm.later[k], applyAt: now + D * 1000 }); });
          await chrome.storage.local.set({ [WAIT_KEY]: waits });
          notes.push(later.join(", ") + " from another device wait" + (later.length === 1 ? "s" : "") + " out the delay");
        }
        var want = { delays: dm.delays, settings: sm.settings };
        if (!(JSON.stringify(want.delays) === JSON.stringify(remote.delays) && JSON.stringify(want.settings) === JSON.stringify(remote.settings))) {
          write[SETTINGS_FILE] = { content: S.settingsFile(dm.delays, sm.settings, now) };
        }
        await chrome.storage.local.set({ [BASE_KEY]: want });
      }

      // ---- requests.json and approvals.json: partner approval from any device (SUITE-SPEC §10; partner-core.js)
      var P = root.FFSPartner, partnerCfg = P ? await P.load() : null, outbox = [];
      if (P && P.active(partnerCfg)) {
        var devId = await deviceId(), devName = await deviceName();
        var pend0 = (await getSettings()).pending || [];
        var held = pend0.filter(function (p) { return P.holdingReason(p, now, partnerCfg); });
        var mineIds = held.map(function (p) { return devId + ":" + p.id; });
        var remoteReq = P.parseRequests(await fileText(data, P.REQUESTS));
        var remoteApp = P.parseApprovals(await fileText(data, P.APPROVALS));
        var ok = await P.acceptApprovals(remoteApp, mineIds, partnerCfg, now);
        if (ok.length) {
          var okIds = ok.map(function (o) { return o.id.slice(devId.length + 1); });
          var pend1 = ((await getSettings()).pending || []).map(function (p) { return okIds.indexOf(p.id) !== -1 ? Object.assign({}, p, { approved: true, approvedBy: "partner, from another device" }) : p; });
          await setSettings({ pending: pend1 });
          held = held.filter(function (p) { return okIds.indexOf(p.id) === -1; });
          notes.push(ok.length + " change(s) approved by your partner on another device");
        }
        var mineReq = held.map(function (p) { return { id: devId + ":" + p.id, from: devName, change: changeText(p), at: p.startAt || p.applyAt || now }; });
        var reqs = P.mergeRequests(remoteReq, devId, mineReq);
        if (JSON.stringify(reqs) !== JSON.stringify(remoteReq)) write[P.REQUESTS] = { content: P.requestsJson(reqs) };
        outbox = (await local(OUTBOX_KEY))[OUTBOX_KEY] || [];
        var apps = P.pruneApprovals(remoteApp.concat(outbox), reqs.map(function (r) { return r.id; }), now);
        if (JSON.stringify(apps) !== JSON.stringify(remoteApp)) write[P.APPROVALS] = { content: P.approvalsJson(apps) };
        await chrome.storage.local.set({ [OTHERS_REQ_KEY]: reqs.filter(function (r) { return r.id.indexOf(devId + ":") !== 0; }) });
      }

      // ---- devices
      var list = [];
      var names = Object.keys((data && data.files) || {}).filter(function (n) { return /^device-[A-Za-z0-9_-]{1,80}\.json$/.test(n); }).slice(0, 30);
      for (var j = 0; j < names.length; j++) { var d = S.parseDevice(await fileText(data, names[j])); if (d) list.push(d); }
      var me = await myState(now);
      var sig = JSON.stringify(me);
      var last = st[DEV_WRITE_KEY] || {};
      if (force || last.sig !== sig || !(now - (last.at || 0) < DEVICE_EVERY_MS) || !(data.files && data.files[S.deviceFileName(me.id)])) {
        write[S.deviceFileName(me.id)] = { content: S.deviceFile(me, now) };
      }
      list = list.filter(function (x) { return x.id !== me.id; });
      list.unshift(S.parseDevice(S.deviceFile(me, now)));
      await chrome.storage.local.set({ [DEVICES_KEY]: { at: now, self: me.id, list: list } });

      // ---- one write for everything
      if (Object.keys(write).length) {
        var w;
        try { w = await fetch(url, { method: "PATCH", headers: gistHeaders(cfg, { "Content-Type": "application/json" }), credentials: "omit", body: JSON.stringify({ files: write }) }); }
        catch (e) { await setStatus(false, "Couldn't reach GitHub while saving."); return { ok: false, msg: "Couldn't save." }; }
        if (!w.ok) { var m1 = "GitHub said HTTP " + w.status + " while saving"; await setStatus(false, m1); return { ok: false, msg: m1 }; }
        if (write[S.deviceFileName(me.id)]) await chrome.storage.local.set({ [DEV_WRITE_KEY]: { sig: sig, at: now } });
        if (outbox.length) await chrome.storage.local.remove(OUTBOX_KEY); // our approvals are in the gist now
        if (write[LOCK_FILE] || (out && remoteLock && remoteLock.until >= out.until)) await chrome.storage.local.remove(OUT_LOCK_KEY);
      } else if (out && remoteLock && remoteLock.until >= out.until) {
        await chrome.storage.local.remove(OUT_LOCK_KEY);
      }
      var msg = notes.length ? "Settings and devices synced: " + notes.join("; ") + "." : "Settings and devices synced.";
      await setStatus(true, msg);
      return { ok: true, msg: msg };
    } catch (e) {
      await setStatus(false, "Sync failed: " + String((e && e.message) || e));
      return { ok: false, msg: String((e && e.message) || e) };
    } finally {
      busy = false;
      if (again) { again = false; schedule(); }
    }
  }

  function schedule() {
    if (timer) clearTimeout(timer);
    timer = setTimeout(function () { timer = null; sync(false); }, 2500);
  }

  // "Lock everywhere": starts here at once, then goes to the gist so the other devices start it too.
  async function lockEverywhere(mins, reason) {
    var now = Date.now();
    var lock = S.newLock(await deviceId(), now, mins, reason, function () { var a = new Uint8Array(1); crypto.getRandomValues(a); return a[0]; });
    var cur = (await local(S.LOCK_KEY))[S.LOCK_KEY] || null;
    var next = S.applyLock(cur, lock, now);
    if (next) await chrome.storage.local.set({ [S.LOCK_KEY]: next });
    var cfg = (await local(GIST_KEY))[GIST_KEY] || {};
    if (!cfg.token || !cfg.id) return { ok: true, local: true, until: (next || cur).until, msg: "Locked on this browser. Set up Sync to lock your other devices too." };
    await chrome.storage.local.set({ [OUT_LOCK_KEY]: lock });
    var r = await sync(true);
    return { ok: true, until: (next || cur).until, msg: r.ok ? "Locked here and sent to your other devices." : "Locked here. Sending to your other devices failed (" + r.msg + "); it will retry." };
  }

  try {
    chrome.alarms.onAlarm.addListener(function (a) { if (a && (a.name === "ffs-sync" || a.name === "ffs-pending-sweep")) sync(false); });
  } catch (e) { /* ignore */ }
  try {
    chrome.runtime.onMessage.addListener(function (msg, sender, reply) {
      if (!msg || sender.id !== chrome.runtime.id || (sender.tab && sender.url && !/^(chrome|moz|ms-browser|safari-web)-extension:/.test(sender.url))) return false;
      if (msg.type === "ffs-lock-everywhere") { lockEverywhere(msg.minutes, msg.reason).then(reply, function (e) { reply({ ok: false, msg: String(e && e.message || e) }); }); return true; }
      if (msg.type === "ffs-partner-approve-remote") {
        (async function () {
          var others = (await local(OTHERS_REQ_KEY))[OTHERS_REQ_KEY] || [];
          if (!others.some(function (r) { return r.id === msg.id; })) return { ok: false, msg: "That request isn't in the gist any more." };
          var r = await root.FFSPartner.approveRemote(String(msg.code || ""), msg.id, await deviceName(), Date.now());
          if (r.error) return { ok: false, msg: r.error === "locked" ? "Too many wrong codes: try again later." : r.error === "wrong" ? "That isn't the partner's code." : r.error === "off" ? "The partner lock is off here." : r.error };
          var box = ((await local(OUTBOX_KEY))[OUTBOX_KEY] || []).concat([r.approval]).slice(-50);
          await chrome.storage.local.set({ [OUTBOX_KEY]: box });
          var sr = await sync(true);
          return { ok: true, msg: sr.ok ? "Approved. The other device applies it at its next sync." : "Approved here; sending it failed (" + sr.msg + "), it will retry." };
        })().then(reply, function (e) { reply({ ok: false, msg: String(e && e.message || e) }); });
        return true;
      }
      if (msg.type === "ffs-suite-sync") { sync(true).then(reply, function (e) { reply({ ok: false, msg: String(e && e.message || e) }); }); return true; }
      return false;
    });
  } catch (e) { /* ignore */ }
  try { chrome.runtime.onStartup.addListener(function () { setTimeout(function () { sync(false); }, 4000); }); } catch (e) { /* ignore */ }
  try { chrome.runtime.onInstalled.addListener(function () { setTimeout(function () { sync(true); }, 6000); }); } catch (e) { /* ignore */ }

  root.FFSSuiteSync = { sync: sync, lockEverywhere: lockEverywhere, KEYS: { BASE_KEY: BASE_KEY, STATUS_KEY: STATUS_KEY, DEVICES_KEY: DEVICES_KEY, WAIT_KEY: WAIT_KEY, NAME_KEY: NAME_KEY } };
})(typeof self !== "undefined" ? self : this);
