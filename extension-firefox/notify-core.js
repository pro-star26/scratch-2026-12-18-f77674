// notify-core.js — tells your partner (or anyone) when something important happens.
// Messages go to a phone notification service (ntfy.sh style: a plain POST of text to a web address)
// or to any web address that accepts a JSON POST (Slack/Discord-style webhooks, IFTTT, your own server).
// Settings live in storage.sync key `notify`: { on, kind:"ntfy"|"webhook", url, weekly, since }.
// Messages that could not be sent wait in storage.local `ffs_notify_q_v1` (at most 50, kept 14 days) and are retried.
(function (root) {
  "use strict";
  var KEY = "notify", QKEY = "ffs_notify_q_v1", LASTKEY = "ffs_notify_weekly_v1";
  var QMAX = 50, QKEEP_MS = 14 * 86400000, WEEK_MS = 7 * 86400000;
  var EVENTS = ["queued", "applied", "partner", "settings", "strikes", "weekly", "test"];

  function validUrl(u) {
    u = String(u || "").trim();
    if (!/^https:\/\/[^\s/]+\.[^\s/]+/i.test(u) && !/^https:\/\/localhost[:/]/i.test(u)) return null;
    return u;
  }
  function randomTopic() {
    var a = new Uint8Array(12);
    (root.crypto || {}).getRandomValues ? root.crypto.getRandomValues(a) : a.forEach(function (_, i) { a[i] = Math.floor(Math.random() * 256); });
    var s = ""; a.forEach(function (b) { s += "abcdefghijklmnopqrstuvwxyz234567".charAt(b % 32); });
    return "focus-" + s;
  }
  function device() {
    var ua = (root.navigator && root.navigator.userAgent) || "";
    return /Android|Mobile/i.test(ua) ? "phone" : "computer";
  }
  async function load() {
    try { var o = await root.chrome.storage.sync.get(KEY); return (o && o[KEY]) || { on: false }; } catch (e) { return { on: false }; }
  }
  function active(c) { return !!(c && c.on && validUrl(c.url)); }
  function ascii(s) { return String(s || "").replace(/[^\x20-\x7e]/g, "").slice(0, 80); }

  async function post(cfg, msg) {
    var url = validUrl(cfg.url);
    if (!url) return false;
    var ctl = typeof AbortController !== "undefined" ? new AbortController() : null;
    var timer = ctl ? setTimeout(function () { ctl.abort(); }, 10000) : null;
    try {
      var init;
      if (cfg.kind === "webhook") {
        var text = "Focus Filter (" + msg.device + "): " + msg.text;
        init = { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ text: text, content: text, title: msg.title, event: msg.event, device: msg.device, at: new Date(msg.t).toISOString() }) };
      } else {
        init = { method: "POST", headers: { "Title": ascii(msg.title) || "Focus Filter", "Tags": msg.event === "weekly" ? "bar_chart" : "lock" }, body: msg.text + "\n(" + msg.device + ")" };
      }
      if (ctl) init.signal = ctl.signal;
      var r = await fetch(url, init);
      return !!(r && r.ok);
    } catch (e) { return false; }
    finally { if (timer) clearTimeout(timer); }
  }

  async function getQ() { try { return ((await root.chrome.storage.local.get(QKEY))[QKEY]) || []; } catch (e) { return []; } }
  async function setQ(q) { try { await root.chrome.storage.local.set({ [QKEY]: q }); } catch (e) { /* ignore */ } }

  var chain = Promise.resolve();
  // Sends everything waiting; whatever fails stays queued.
  function flush(cfgOverride) {
    var run = async function () {
      var cfg = cfgOverride || await load();
      var q = await getQ(), now = Date.now(), keep = [];
      if (!active(cfg)) return { sent: 0, left: q.length };
      var sent = 0;
      for (var i = 0; i < q.length; i++) {
        if (now - q[i].t > QKEEP_MS) continue;
        if (await post(cfg, q[i])) sent++; else keep.push(q[i]);
      }
      await setQ(keep.slice(-QMAX));
      return { sent: sent, left: keep.length };
    };
    chain = chain.then(run, run);
    return chain;
  }
  // Adds a message and tries to send straight away. `cfgOverride` lets a change of settings
  // announce itself to the address that was set BEFORE the change.
  async function notify(event, title, text, cfgOverride) {
    var cfg = cfgOverride || await load();
    if (!active(cfg)) return { queued: false };
    if (cfg.events && cfg.events[event] === false) return { queued: false };
    var q = await getQ();
    q.push({ t: Date.now(), event: event, title: title, text: String(text).slice(0, 600), device: device() });
    await setQ(q.slice(-QMAX));
    return flush(cfg);
  }

  function fmtSecs(s) { var m = Math.round(s / 60); return m >= 60 ? (Math.floor(m / 60) + "h " + (m % 60) + "m") : (m + "m"); }
  // Plain-words digest of the last 7 days from the report history (see FFSLimits.dayTotals).
  function digestText(history, nowMs, L) {
    var secs = 0, strikes = 0, clean = 0, top = {};
    for (var i = 0; i < 7; i++) {
      var k = L.dayKey(nowMs - i * 86400000), rec = (history || {})[k];
      var t = L.dayTotals(rec);
      secs += t.secs; strikes += t.strikes; if (!t.strikes) clean++;
      if (rec && rec.secs) Object.keys(rec.secs).forEach(function (h) { top[h] = (top[h] || 0) + rec.secs[h]; });
    }
    var names = Object.keys(top).sort(function (a, b) { return top[b] - top[a]; }).slice(0, 3).map(function (h) { return h + " " + fmtSecs(top[h]); });
    return "Last 7 days: " + fmtSecs(secs) + " on watched sites" + (names.length ? " (" + names.join(", ") + ")" : "") + "; " + strikes + " block screen" + (strikes === 1 ? "" : "s") + "; " + clean + " of 7 days with none.";
  }
  async function weeklyDue(cfg, now) {
    if (!active(cfg) || cfg.weekly === false) return false;
    var last = 0;
    try { last = ((await root.chrome.storage.local.get(LASTKEY))[LASTKEY]) || 0; } catch (e) { /* ignore */ }
    if (!last) { try { await root.chrome.storage.local.set({ [LASTKEY]: now }); } catch (e) { /* ignore */ } return false; } // first week starts now
    return now - last >= WEEK_MS;
  }
  async function markWeekly(now) { try { await root.chrome.storage.local.set({ [LASTKEY]: now }); } catch (e) { /* ignore */ } }

  root.FFSNotify = { KEY: KEY, QKEY: QKEY, EVENTS: EVENTS, validUrl: validUrl, randomTopic: randomTopic, load: load, active: active, notify: notify, flush: flush, getQ: getQ, digestText: digestText, weeklyDue: weeklyDue, markWeekly: markWeekly, post: post };
})(typeof self !== "undefined" ? self : this);
