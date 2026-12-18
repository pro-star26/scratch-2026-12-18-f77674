// suite-core.js — the gist files shared by all three apps (SUITE-SPEC.md §5): settings.json, device-<id>.json and
// lock.json. Only pure logic lives here (merging, checking, what a device row says), so it can be tested on its
// own; suite-sync.js does the reading and writing. Loaded by the background, the settings page and the
// downtime/lock screen (content-sleep.js), which only uses the lock part.
//
// Every time is checked against the trusted clock (Date.now() from clock.js), never the bare wall clock.
(function (root) {
  "use strict";

  var GROUPS = ["schedules", "apps", "websites", "extensions", "curfew", "ai", "downloads", "rules", "protection"];
  // The extension has one delay for its written rules (sites.rules.delaySeconds). Its rules are mostly website rules,
  // so that one delay stands for both of these groups. The other groups belong to the Mac and Pixel apps and are
  // passed through untouched.
  var OWN_GROUPS = ["rules", "websites"];
  var MAX_DELAY_MIN = 30 * 24 * 60;      // a delay longer than 30 days is treated as a typo
  var MAX_LOCK_MS = 7 * 86400000;        // a lock further ahead than 7 days is cut to 7 days
  var STALE_MS = 15 * 60000;             // "not seen for X" after 15 minutes (spec §6)
  var LOCK_KEY = "ffs_lock_v1";          // storage.local: { until, id, from, reason, applied: [ids] }

  function isObj(v) { return !!v && typeof v === "object" && !Array.isArray(v); }
  function same(a, b) { return JSON.stringify(a) === JSON.stringify(b); }
  function clone(v) { return v === undefined ? undefined : JSON.parse(JSON.stringify(v)); }
  function iso(ms) { return new Date(ms).toISOString(); }
  function parseTime(s) { var t = typeof s === "string" ? Date.parse(s) : NaN; return isFinite(t) ? t : null; }
  function minutes(v) {
    var n = Number(v);
    if (typeof v === "boolean" || v === null || v === "" || !isFinite(n) || n < 0) return null;
    return Math.min(n, MAX_DELAY_MIN);
  }

  // ---------- settings.json ----------
  // { "format":"ffs-settings","version":1,"updatedAt":ISO,"delays":{ "<group>": minutes },"settings":{ ... } }
  function parseSettingsFile(text) {
    var j;
    try { j = typeof text === "string" ? JSON.parse(text) : text; } catch (e) { return { error: "not JSON" }; }
    if (!isObj(j) || j.format !== "ffs-settings") return { error: "not a settings file" };
    if (typeof j.version !== "number" || j.version > 1) return { error: "made by a newer app (version " + j.version + ")" };
    var delays = {};
    if (isObj(j.delays)) Object.keys(j.delays).forEach(function (g) { var m = minutes(j.delays[g]); if (m !== null && /^[a-z][a-z0-9_-]{0,31}$/.test(g)) delays[g] = m; });
    return { delays: delays, settings: isObj(j.settings) ? j.settings : {}, updatedAt: parseTime(j.updatedAt) };
  }
  function settingsFile(delays, settings, nowMs) {
    return JSON.stringify({ format: "ffs-settings", version: 1, updatedAt: iso(nowMs), delays: delays, settings: settings }, null, 2) + "\n";
  }

  // Delays: a three-way merge per group, stricter wins.
  //   base   = what this device and the gist agreed on last time (null on the first sync)
  //   local  = this device's own groups (only OWN_GROUPS), in minutes
  //   remote = the gist's delays
  // Result: { delays: what to write to the gist, raise: minutes to apply now (or null), lower: minutes to queue
  // behind the current delay (or null) }. A group only one side changed takes that side's value; a group both
  // changed takes the larger. Groups this device doesn't have are kept as the gist has them.
  function mergeDelays(base, local, remote) {
    base = isObj(base) ? base : null;
    remote = isObj(remote) ? remote : {};
    var out = {}, want = null;
    Object.keys(remote).forEach(function (g) { out[g] = remote[g]; });
    Object.keys(local).forEach(function (g) {
      var L = local[g], R = remote[g], B = base ? base[g] : undefined, V;
      if (R === undefined) V = L;
      else if (L === R) V = L;
      else if (B === undefined) V = Math.max(L, R);
      else if (L !== B && R === B) V = L;          // only this device changed it (a lowering here already waited)
      else if (L === B && R !== B) V = R;          // only the other side changed it
      else V = Math.max(L, R);                     // both changed: stricter wins
      out[g] = V;
    });
    // This device has one delay for all its groups: it follows the strictest of them.
    var mine = Object.keys(local);
    if (mine.length) {
      var cur = Math.max.apply(null, mine.map(function (g) { return local[g]; }));
      want = Math.max.apply(null, mine.map(function (g) { return out[g]; }));
      // Groups this device stands for move together, so the file says the same as the device will.
      if (want > cur) mine.forEach(function (g) { out[g] = Math.max(out[g], want); });
      return { delays: out, raise: want > cur ? want : null, lower: want < cur ? want : null };
    }
    return { delays: out, raise: null, lower: null };
  }

  // Other settings: last writer wins, per key, three-way. A key whose rule is "protect" that would WEAKEN protection
  // goes to `later` (applied only after the delay); "tighten" keys are only ever taken when they tighten.
  //   rules: { key: { kind: "lww" | "protect" | "tighten", weakens: function (from, to) -> bool } }
  //   localAt: { key: ms } when this device last changed each key (unknown = now: this device's change wins a tie)
  //   remoteAt: the gist file's updatedAt (ms)
  // Result: { settings: what to write, now: { key: value } to apply here at once, later: { key: value } }
  function mergeSettings(base, local, remote, rules, localAt, remoteAt, nowMs) {
    base = isObj(base) ? base : null;
    remote = isObj(remote) ? remote : {};
    var out = {}, applyNow = {}, later = {};
    Object.keys(remote).forEach(function (k) { out[k] = clone(remote[k]); });
    Object.keys(rules).forEach(function (k) {
      var rule = rules[k], L = local[k], R = remote[k], B = base ? base[k] : undefined, take;
      if (L === undefined && R === undefined) return;
      if (R === undefined || same(L, R)) take = "local";
      else if (L === undefined) take = "remote";
      else if (base && same(L, B)) take = "remote";
      else if (base && same(R, B)) take = "local";
      else {
        var known = localAt && typeof localAt[k] === "number";
        // First sync on this device and never changed here: take what the gist already has, so a new browser
        // joins the others instead of overwriting them with its defaults.
        if (!base && !known) take = "remote";
        else take = typeof remoteAt === "number" && remoteAt > (known ? localAt[k] : nowMs) ? "remote" : "local";
      }
      if (take === "local") { if (L !== undefined) out[k] = clone(L); return; }
      var weak = rule.weakens ? !!rule.weakens(L, R) : false;
      if (rule.kind === "tighten") {
        if (weak) { out[k] = clone(L); return; }   // never loosened from another device: this device keeps its own
        out[k] = clone(R); applyNow[k] = clone(R); return;
      }
      out[k] = clone(R);
      if (rule.kind === "protect" && weak) later[k] = clone(R); else applyNow[k] = clone(R);
    });
    return { settings: out, now: applyNow, later: later };
  }

  // ---------- lock.json ----------
  // { "format":"ffs-lock","version":1,"id":uuid,"from":device-id,"until":ISO,"reason" }
  function parseLock(text) {
    var j;
    try { j = typeof text === "string" ? JSON.parse(text) : text; } catch (e) { return null; }
    if (!isObj(j) || j.format !== "ffs-lock" || typeof j.version !== "number" || j.version > 1) return null;
    var until = parseTime(j.until);
    if (until === null || typeof j.id !== "string" || !j.id || j.id.length > 100) return null;
    return { id: j.id, from: typeof j.from === "string" ? j.from.slice(0, 100) : "", until: until, reason: typeof j.reason === "string" ? j.reason.slice(0, 200) : "" };
  }
  function lockFile(lock) {
    return JSON.stringify({ format: "ffs-lock", version: 1, id: lock.id, from: lock.from, until: iso(lock.until), reason: lock.reason || "" }, null, 2) + "\n";
  }
  // Apply a lock to this device's lock state. Returns the new state, or null when nothing changes. A lock already
  // applied is never applied twice, one that has ended is ignored, and a lock never shortens the current one.
  function applyLock(state, lock, nowMs) {
    state = isObj(state) ? state : {};
    var applied = Array.isArray(state.applied) ? state.applied : [];
    if (!lock || applied.indexOf(lock.id) !== -1) return null;
    if (!(lock.until > nowMs)) return null;
    var until = Math.min(lock.until, nowMs + MAX_LOCK_MS);
    var cur = typeof state.until === "number" && state.until > nowMs ? state.until : 0;
    var next = { until: Math.max(cur, until), id: lock.id, from: lock.from, reason: until >= cur ? lock.reason : (state.reason || lock.reason), applied: applied.concat(lock.id).slice(-50) };
    return next;
  }
  function lockedUntil(state, nowMs) {
    return isObj(state) && typeof state.until === "number" && state.until > nowMs ? state.until : 0;
  }
  function newLock(fromId, nowMs, mins, reason, rand) {
    var m = Math.max(1, Math.min(Number(mins) || 0, MAX_LOCK_MS / 60000));
    return { id: uuid(rand), from: fromId, until: nowMs + Math.round(m * 60000), reason: String(reason || "").slice(0, 200) };
  }
  function uuid(rand) {
    var b = new Array(16);
    for (var i = 0; i < 16; i++) b[i] = rand ? rand() : Math.floor(Math.random() * 256);
    b[6] = (b[6] & 15) | 64; b[8] = (b[8] & 63) | 128;
    var h = b.map(function (x) { return (x < 16 ? "0" : "") + x.toString(16); }).join("");
    return h.slice(0, 8) + "-" + h.slice(8, 12) + "-" + h.slice(12, 16) + "-" + h.slice(16, 20) + "-" + h.slice(20);
  }

  // ---------- device-<id>.json ----------
  var KINDS = ["mac", "android", "firefox", "edge", "chrome"];
  function deviceFileName(id) { return "device-" + String(id).replace(/[^A-Za-z0-9_-]/g, "") + ".json"; }
  function deviceFile(d, nowMs) {
    return JSON.stringify({
      format: "ffs-device", version: 1, id: d.id, name: d.name, kind: d.kind, app: d.app, at: iso(nowMs),
      locked: !!d.locked, lockUntil: d.lockUntil ? iso(d.lockUntil) : null, reason: d.reason || "",
      downtime: !!d.downtime, protection: d.protection === "off" || d.protection === "warn" ? d.protection : "ok",
      focusSession: d.focusSession ? iso(d.focusSession) : null
    }, null, 2) + "\n";
  }
  function parseDevice(text) {
    var j;
    try { j = typeof text === "string" ? JSON.parse(text) : text; } catch (e) { return null; }
    if (!isObj(j) || j.format !== "ffs-device" || typeof j.version !== "number" || j.version > 1 || typeof j.id !== "string" || !j.id) return null;
    var at = parseTime(j.at);
    return {
      id: j.id.slice(0, 100), name: typeof j.name === "string" && j.name.trim() ? j.name.trim().slice(0, 60) : "Device",
      kind: KINDS.indexOf(j.kind) !== -1 ? j.kind : "other", app: typeof j.app === "string" ? j.app.slice(0, 60) : "",
      at: at, locked: j.locked === true, lockUntil: parseTime(j.lockUntil), reason: typeof j.reason === "string" ? j.reason.slice(0, 200) : "",
      downtime: j.downtime === true, protection: ["ok", "warn", "off"].indexOf(j.protection) !== -1 ? j.protection : "ok",
      focusSession: parseTime(j.focusSession)
    };
  }
  function ago(ms) {
    var m = Math.max(0, Math.round(ms / 60000));
    if (m < 1) return "just now";
    if (m < 60) return m + " min";
    var h = Math.round(m / 60);
    if (h < 48) return h + " h";
    return Math.round(h / 24) + " days";
  }
  // What one row of Today > All devices says. state: "locked" (red), "downtime" (orange), "fine" (green), "stale" (grey)
  function deviceRow(d, nowMs, selfId) {
    var age = d.at === null ? Infinity : nowMs - d.at;
    var stale = age > STALE_MS;
    var locked = d.locked && (!d.lockUntil || d.lockUntil > nowMs);
    var state = locked ? "locked" : d.downtime ? "downtime" : "fine";
    var status = locked ? "Locked" + (d.lockUntil ? " until " + hhmm(d.lockUntil) : "") : d.downtime ? "Downtime" : d.protection === "off" ? "Protection off" : d.protection === "warn" ? "Needs attention" : "Fine";
    var seen = d.at === null ? "never seen" : stale ? "not seen for " + ago(age) : "last seen " + ago(age) + (age < 60000 ? "" : " ago");
    return { id: d.id, name: d.name + (d.id === selfId ? " (this browser)" : ""), kind: d.kind, state: stale ? "stale" : state, stale: stale, status: status, seen: seen, warn: d.protection !== "ok" };
  }
  function hhmm(ms) { var d = new Date(ms); return ("0" + d.getHours()).slice(-2) + ":" + ("0" + d.getMinutes()).slice(-2); }

  // ---------- what counts as weakening, for the settings the extension shares ----------
  // notify: messages to your partner. Switching them off, or sending them somewhere else, weakens protection.
  function notifyWeakens(from, to) {
    var on = function (c) { return !!(c && c.on && c.url); };
    if (!on(from)) return false;
    if (!on(to)) return true;
    return String(from.url) !== String(to.url) || (from.weekly && !to.weekly);
  }
  // partner lock: only ever switched on (or kept) through sync, never off or to a different code.
  function partnerWeakens(from, to) {
    var on = function (p) { return !!(p && p.on && p.hash && p.salt); };
    if (!on(from)) return false;
    if (!on(to)) return true;
    return from.hash !== to.hash || from.salt !== to.salt || (Number(to.fallbackDays) || 0) > 0 && (Number(to.fallbackDays) || 0) < (Number(from.fallbackDays) || Infinity);
  }
  var SETTING_RULES = {
    theme: { kind: "lww" },
    accent: { kind: "lww" },
    toolbar: { kind: "lww" },
    quickActions: { kind: "lww" },
    notify: { kind: "protect", weakens: notifyWeakens },
    partner: { kind: "tighten", weakens: partnerWeakens }
  };

  // ---------- guard: a loosening must have waited ----------
  // Settings live in browser storage, which the settings page (and its developer tools) can write directly. The
  // background compares every change to the written rules and their delay with the one before. A loosening is
  // accepted only when it needs no wait (tightening, delay 0, a finished trial) or when a waiting change for exactly
  // that was due (isDue: time is up and, with a partner lock, the partner said yes). Anything else is undone.
  // Returns null when the change is fine, else { lines, delaySeconds, undone: [text] } to write back.
  function guardRules(T, oldSites, newSites, oldPending, nowMs, isDue) {
    var oR = (oldSites && oldSites.rules) || null, nR = (newSites && newSites.rules) || null;
    if (!oR || !nR) return null;
    if (oR.cleanSlate !== 1) return null; // the one-time 2.31.2 reset is not a user edit
    var oL = Array.isArray(oR.lines) ? oR.lines : [], nL = Array.isArray(nR.lines) ? nR.lines : [];
    var oD = Number(oR.delaySeconds) || 0, nD = Number(nR.delaySeconds) || 0;
    var due = (oldPending || []).filter(function (p) { return p && isDue(p); });
    var undone = [], lines = nL.slice(), delay = nD;
    var diff = T.diffLines(oL, nL, oD);
    var check = function (x, add) {
      if (x.instant || !(x.delaySeconds > 0)) return;
      if (!add && T.isExpired(x.line, nowMs)) return;
      var ok = due.some(function (p) { return p.list === "rulesLine" && p.action === (add ? "add" : "remove") && String(p.value).trim() === x.line; });
      if (ok) return;
      if (add) { var i = lines.map(function (l) { return String(l).trim(); }).indexOf(x.line); if (i !== -1) lines.splice(i, 1); }
      else lines.push(x.line);
      undone.push((add ? "added " : "removed ") + x.line);
    };
    diff.adds.forEach(function (x) { check(x, true); });
    diff.removes.forEach(function (x) { check(x, false); });
    if (nD < oD && !due.some(function (p) { return p.site === "rules" && p.list === "delay" && Number(p.value) === nD; })) {
      delay = oD; undone.push("delay lowered to " + nD + " s");
    }
    return undone.length ? { lines: lines, delaySeconds: delay, undone: undone } : null;
  }

  // Lock state for the page this runs in, kept current from storage.local (FFSRulesText.lockActive reads it, so a
  // lock from "Lock everywhere" also stops loosening from being started, like a `lock` rule does).
  var cachedLock = null;
  function watchLock() {
    try {
      var st = root.chrome && root.chrome.storage && root.chrome.storage.local;
      if (!st) return;
      st.get(LOCK_KEY, function (o) { try { cachedLock = (o && o[LOCK_KEY]) || null; } catch (e) { /* ignore */ } });
      root.chrome.storage.onChanged.addListener(function (ch, area) { if (area === "local" && ch[LOCK_KEY]) cachedLock = ch[LOCK_KEY].newValue || null; });
    } catch (e) { /* no extension storage here (tests) */ }
  }
  watchLock();

  root.FFSSuite = {
    GROUPS: GROUPS, OWN_GROUPS: OWN_GROUPS, SETTING_RULES: SETTING_RULES, LOCK_KEY: LOCK_KEY, STALE_MS: STALE_MS, MAX_LOCK_MS: MAX_LOCK_MS,
    parseSettingsFile: parseSettingsFile, settingsFile: settingsFile, mergeDelays: mergeDelays, mergeSettings: mergeSettings,
    parseLock: parseLock, lockFile: lockFile, applyLock: applyLock, lockedUntil: lockedUntil, newLock: newLock, uuid: uuid,
    deviceFileName: deviceFileName, deviceFile: deviceFile, parseDevice: parseDevice, deviceRow: deviceRow, ago: ago,
    notifyWeakens: notifyWeakens, partnerWeakens: partnerWeakens, guardRules: guardRules,
    lockedNow: function (nowMs) { return lockedUntil(cachedLock, typeof nowMs === "number" ? nowMs : Date.now()); },
    _setCachedLock: function (s) { cachedLock = s; }
  };
})(typeof self !== "undefined" ? self : this);
