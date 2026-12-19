// limits-core.js — shared logic for per-website daily time limits.
// Loaded by the background page, the options page and the content script.
//
// Data lives in sites.web (the delay for changing it lives in sites.limits):
//   timeLimits:       [{ domain: "reddit.com", minutes: 30 }]                  whole site
//                     [{ domain: "instagram.com", path: "/reels", minutes: 30 }]  one section
//   pausedTimeLimits: same shape (kept, not enforced)
// A limit's key is domain + path ("instagram.com/reels"). A visit counts against
// EVERY limit that matches it, so "instagram.com" 60 min and "instagram.com/reels"
// 30 min can both be set: Reels time counts toward both, and Reels blocks first.
// Time used today is device-local (chrome.storage.local), keyed by that key.
//
// Same commitment rules as the rest of the extension:
//   adding a limit, lowering one, restoring a paused one  -> instant (tightens)
//   raising a limit, pausing one                           -> delayed (loosens)
//   deleting an already-paused one                         -> instant (nothing enforced)
// Listed by several content-script entries: parsed once per page, then reused.
var FFSLimits = (typeof FFSLimits !== "undefined" && FFSLimits) || (function () {
  "use strict";

  var MAX_MINUTES = 1440;

  // "https://www.BBC.co.uk/news?x=1" -> "bbc.co.uk". Returns null if it
  // doesn't look like a domain.
  function normalizeDomain(input) {
    var s = String(input == null ? "" : input).trim().toLowerCase();
    if (!s) return null;
    s = s.replace(/^[a-z][a-z0-9+.-]*:\/\//, ""); // scheme
    s = s.replace(/^[^@/]*@/, ""); // user@
    s = s.split(/[/?#]/)[0]; // path/query/hash
    s = s.replace(/:\d+$/, ""); // port
    s = s.replace(/^www\./, "");
    s = s.replace(/\.+$/, "");
    if (!/^[a-z0-9-]+(\.[a-z0-9-]+)+$/.test(s)) return null;
    return s;
  }

  function normalizeMinutes(input) {
    var n = Math.floor(Number(input));
    if (!isFinite(n) || n < 1) return null;
    return Math.min(n, MAX_MINUTES);
  }

  // host "old.reddit.com" matches domain "reddit.com"; "notreddit.com" does not.
  // Archive, cache, translate and reader services show another site's page under their own address.
  // unwrapProxy("web.archive.org", "/web/2020/https://reddit.com/r/x?y=1") -> { host: "reddit.com", path: "/r/x", via: "web.archive.org" }
  // Returns null when the address isn't one of those, or doesn't carry the real address (archive.ph short ids).
  function parseInner(raw) {
    var t = String(raw || "");
    try { t = decodeURIComponent(t); } catch (e) { /* keep as is */ }
    var m = t.match(/^(?:https?:)?\/*([a-z0-9][a-z0-9.-]*\.[a-z]{2,})(\/[^#]*)?/i);
    if (!m) return null;
    return { host: m[1].toLowerCase(), path: (m[2] || "/").split("?")[0] || "/", pq: m[2] || "/" };
  }
  function unwrapProxy(host, pathAndQuery) {
    host = String(host || "").toLowerCase().replace(/^www\./, "");
    var pq = String(pathAndQuery || "/");
    var m, inner = null;
    if (host === "web.archive.org" || host === "archive.org") {
      m = pq.match(/^\/(?:web|wayback)\/(?:[0-9a-z_*]+\/)?(.+)$/i); if (m) inner = parseInner(m[1]);
    } else if (/^(archive\.(ph|today|is|md|li|vn|fo)|archiveofyourself\.com)$/.test(host)) {
      m = pq.match(/^\/(?:newest\/|[0-9]{4,}[0-9a-z]*\/|o\/[a-z0-9]+\/)?(https?:.+)$/i); if (m) inner = parseInner(m[1]);
    } else if (host === "12ft.io" || host === "1ft.io" || host === "r.jina.ai" || host === "outline.com") {
      m = pq.match(/^\/(?:proxy\?q=)?(.+)$/i); if (m) inner = parseInner(m[1]);
    } else if (host === "translate.google.com") {
      m = pq.match(/[?&]u=([^&]+)/); if (m) inner = parseInner(m[1]);
    } else if (/\.translate\.goog$/.test(host)) {
      var lab = host.slice(0, -".translate.goog".length).replace(/--/g, "\u0001").replace(/-/g, ".").replace(/\u0001/g, "-");
      inner = { host: lab, path: pq.split(/[?#]/)[0] || "/" };
    } else if (host === "webcache.googleusercontent.com") {
      m = pq.match(/[?&]q=cache:(?:[^:&]*:)?([^&+ ]+)/i); if (m) inner = parseInner(m[1]);
    } else if (host === "cc.bingj.com") {
      m = pq.match(/[?&]url=([^&]+)/); if (m) inner = parseInner(m[1]);
    } else if (host === "cdn.ampproject.org" || /\.cdn\.ampproject\.org$/.test(host)) {
      m = pq.match(/^\/[a-z]\/(?:s\/)?(.+)$/i); if (m) inner = parseInner(m[1]);
    } else if (host === "google.com" || /^[a-z]+\.google\.[a-z.]+$/.test(host)) {
      m = pq.match(/^\/amp\/(?:s\/)?(.+)$/i); if (m) inner = parseInner(m[1]);
    }
    if (!inner || inner.host === host) return null;
    // a wrapped address can itself be wrapped (archive of a translate page): unwrap once more
    var deeper = inner.host !== host ? unwrapProxy(inner.host, inner.pq || inner.path) : null;
    var out = deeper || inner;
    return { host: out.host, path: out.path, via: host };
  }

  // Other addresses that open the same site. Writing either one covers both (and their subdomains).
  var HOST_ALIASES = {
    "reddit.com": ["redd.it", "reddit.app.link"],
    "youtube.com": ["youtu.be", "youtube-nocookie.com"],
    "twitter.com": ["x.com", "t.co"],
    "x.com": ["twitter.com", "t.co"],
    "facebook.com": ["fb.com", "fb.me", "fb.watch"],
    "instagram.com": ["instagr.am"],
    "twitch.tv": ["twitch.com"],
    "linkedin.com": ["lnkd.in"],
    "tiktok.com": ["tiktokv.com"]
  };
  function plainHostMatches(host, domain) {
    return host === domain || host.length > domain.length && host.slice(-(domain.length + 1)) === "." + domain;
  }
  function hostMatches(host, domain) {
    host = String(host || "").toLowerCase().replace(/\.+$/, "");
    if (!host || !domain) return false;
    if (plainHostMatches(host, domain)) return true;
    var al = HOST_ALIASES[domain];
    if (al) for (var i = 0; i < al.length; i++) if (plainHostMatches(host, al[i])) return true;
    return false;
  }

  // Sections we know the URL shapes of. `path` is the canonical form stored in a
  // limit; `prefixes` are the URL paths that count as being in that section.
  var PRESETS = {
    "instagram.com": {
      name: "Instagram",
      sections: [
        { path: "/reels", label: "Reels", prefixes: ["/reels", "/reel"] },
        { path: "/explore", label: "Explore", prefixes: ["/explore"] },
        { path: "/stories", label: "Stories", prefixes: ["/stories"] }
      ]
    },
    "youtube.com": {
      name: "YouTube",
      sections: [{ path: "/shorts", label: "Shorts", prefixes: ["/shorts"] }]
    },
    "snapchat.com": {
      name: "Snapchat",
      sections: [
        { path: "/spotlight", label: "Spotlight", prefixes: ["/spotlight"] },
        { path: "/stories", label: "Stories", prefixes: ["/stories"] }
      ]
    }
  };

  function presetSection(domain, path) {
    var p = PRESETS[domain];
    if (!p || !path) return null;
    for (var i = 0; i < p.sections.length; i++) {
      var sec = p.sections[i];
      if (sec.path === path || sec.prefixes.indexOf(path) !== -1) return sec;
    }
    return null;
  }

  // "https://www.Instagram.com/reels/abc?x=1" -> { domain: "instagram.com", path: "/reels" }
  // "reddit.com" -> { domain: "reddit.com", path: "" }. Returns null if not a site.
  // Known sections are stored in their canonical form ("/reel" -> "/reels").
  function normalizeTarget(input) {
    var domain = normalizeDomain(input);
    if (!domain) return null;
    var s = String(input).trim().toLowerCase();
    s = s.replace(/^[a-z][a-z0-9+.-]*:\/\//, "").replace(/^[^@/]*@/, "");
    var slash = s.indexOf("/");
    var path = "";
    if (slash !== -1) {
      path = s.slice(slash).split(/[?#]/)[0].replace(/\/{2,}/g, "/").replace(/\/+$/, "");
      if (path === "/") path = "";
    }
    var sec = presetSection(domain, path) || presetSection(domain, path.split("/").slice(0, 2).join("/"));
    if (sec) path = sec.path;
    return { domain: domain, path: path };
  }

  // Weekly limits are tracked under a separate key ("@week" suffix) from daily ones.
  function keyOf(l) {
    return String(l && l.domain || "").toLowerCase() + String(l && l.path || "").toLowerCase() + (l && l.period === "week" ? "@week" : "");
  }

  function prefixesOf(l) {
    var path = String(l && l.path || "").toLowerCase();
    if (!path) return [];
    var sec = presetSection(String(l.domain).toLowerCase(), path);
    return sec ? sec.prefixes : [path];
  }

  // The path as a server would read it: percent-encoded letters decoded (/%72eels = /reels), repeated slashes
  // collapsed (//reels = /reels), and ./.. segments resolved. Used for every path comparison.
  function normPath(p) {
    var s = String(p || "/");
    try { s = s.replace(/%([0-9a-f]{2})/gi, function (m, h) { var c = String.fromCharCode(parseInt(h, 16)); return /[A-Za-z0-9\-._~]/.test(c) ? c : m; }); } catch (e) { /* keep as is */ }
    s = s.toLowerCase().split(/[?#;]/)[0];
    var out = [];
    s.split("/").forEach(function (seg) {
      if (seg === "" || seg === ".") return;
      if (seg === "..") { out.pop(); return; }
      out.push(seg);
    });
    return "/" + out.join("/");
  }

  function pathMatches(pathname, l) {
    var prefixes = prefixesOf(l);
    if (prefixes.length === 0) return true; // whole-site limit
    var pn = normPath(pathname);
    for (var i = 0; i < prefixes.length; i++) {
      if (pn === prefixes[i] || pn.indexOf(prefixes[i] + "/") === 0) return true;
    }
    return false;
  }

  // Human name: "Instagram Reels", "reddit.com", "bbc.co.uk/news".
  function labelOf(l) {
    var domain = String(l && l.domain || "").toLowerCase();
    var path = String(l && l.path || "").toLowerCase();
    var sec = presetSection(domain, path);
    var weekly = l && l.period === "week" ? " (weekly)" : "";
    if (sec) return PRESETS[domain].name + " " + sec.label + weekly;
    return domain + path + weekly;
  }

  // Every limit that this page (host + path) counts against.
  function matching(host, pathname, limits) {
    return (limits || []).filter(function (l) {
      return l && hostMatches(host, l.domain) && pathMatches(pathname, l);
    });
  }

  // Looks a limit up by its key ("instagram.com/reels") in a list.
  function find(list, key) {
    var k = String(key || "").toLowerCase();
    for (var i = 0; i < (list || []).length; i++) {
      if (keyOf(list[i]) === k) return list[i];
    }
    return null;
  }

  // Local-calendar day, e.g. "2026-11-04". The daily allowance resets when this changes.
  function dayKey(ms) {
    var d = new Date(ms);
    function p(n) { return (n < 10 ? "0" : "") + n; }
    return d.getFullYear() + "-" + p(d.getMonth() + 1) + "-" + p(d.getDate());
  }

  // Local-calendar Monday of the week containing ms, e.g. "2026-11-23". Weekly allowances reset when it changes.
  function weekKey(ms) {
    var d = new Date(ms);
    var back = (d.getDay() + 6) % 7; // Monday = 0
    return dayKey(new Date(d.getFullYear(), d.getMonth(), d.getDate() - back).getTime());
  }

  // One map of seconds used, from the stored usage object: daily keys as-is, weekly keys ("…@week") too,
  // each only if its day / week is still current.
  // `extra` (optional) is the same shape, summed from the user's other devices: their time counts too.
  function usageMap(u, now, extra) {
    var out = {};
    var t = now == null ? Date.now() : now;
    [u, extra].forEach(function (x) {
      if (!x) return;
      if (x.week === weekKey(t) && x.wsecs) Object.keys(x.wsecs).forEach(function (k) { out[k] = (out[k] || 0) + x.wsecs[k]; });
      if (x.day === dayKey(t) && x.secs) Object.keys(x.secs).forEach(function (k) { out[k] = (out[k] || 0) + x.secs[k]; });
    });
    return out;
  }

  // ---------- AI usage (counts of model calls; the Anthropic ones cost credits) ----------
  // record: { day, week, d:{anthropic,local,cache,prefilter,budget}, w:{anthropic} }
  function aiRecord(rec, nowMs) {
    var t = nowMs == null ? Date.now() : nowMs;
    var r = rec && typeof rec === "object" ? rec : {};
    if (r.day !== dayKey(t)) { r.day = dayKey(t); r.d = {}; }
    if (r.week !== weekKey(t)) { r.week = weekKey(t); r.w = {}; }
    if (!r.d) r.d = {};
    if (!r.w) r.w = {};
    return r;
  }
  // budget: { day: N|null, week: N|null } (from `ai budget` lines); true once Anthropic calls reach it
  function aiOut(rec, budget, nowMs) {
    if (!budget) return false;
    var r = aiRecord(rec ? JSON.parse(JSON.stringify(rec)) : null, nowMs);
    if (budget.day != null && (r.d.anthropic || 0) >= budget.day) return true;
    if (budget.week != null && (r.w.anthropic || 0) >= budget.week) return true;
    return false;
  }

  // Other devices' published counters ([{ d, s, w, ws, t }]) -> one usage object for today / this week.
  function sumDevices(devs, now) {
    var t = now == null ? Date.now() : now;
    var out = { day: dayKey(t), secs: {}, week: weekKey(t), wsecs: {} };
    (devs || []).forEach(function (d) {
      if (!d) return;
      if (d.d === out.day && d.s) Object.keys(d.s).forEach(function (k) { out.secs[k] = (out.secs[k] || 0) + (Number(d.s[k]) || 0); });
      if (d.w === out.week && d.ws) Object.keys(d.ws).forEach(function (k) { out.wsecs[k] = (out.wsecs[k] || 0) + (Number(d.ws[k]) || 0); });
    });
    return out;
  }

  // Strikes: how often a block screen was shown. Stored as { day, hosts:{host:n}, week, whosts:{host:n} }.
  // -> function(site, period) -> count; site is a domain (counts it and its subdomains) or "*" for everything.
  function strikeCounter(u, now) {
    var t = now == null ? Date.now() : now;
    return function (site, period) {
      if (!u) return 0;
      if (period === "hour") { // the most block screens inside any single hour today
        if (u.day !== dayKey(t) || !u.ts) return 0;
        var all = [];
        Object.keys(u.ts).forEach(function (h) { if (site === "*" || hostMatches(h, site)) all = all.concat(u.ts[h]); });
        all.sort(function (a, b) { return a - b; });
        var best = 0, lo = 0;
        for (var i = 0; i < all.length; i++) { while (all[i] - all[lo] >= 3600000) lo++; best = Math.max(best, i - lo + 1); }
        return best;
      }
      var map = period === "week" ? (u.week === weekKey(t) ? u.whosts : null) : (u.day === dayKey(t) ? u.hosts : null);
      if (!map) return 0;
      var total = 0;
      Object.keys(map).forEach(function (h) { if (site === "*" || hostMatches(h, site)) total += map[h]; });
      return total;
    };
  }

  // Would changing `domain` to `minutes` loosen restriction? (new = tightens)
  function isLoosening(web, key, minutes) {
    var cur = find(web.timeLimits, key);
    return !!cur && minutes > cur.minutes;
  }

  function ensureShape(web) {
    var changed = false;
    if (!Array.isArray(web.timeLimits)) { web.timeLimits = []; changed = true; }
    if (!Array.isArray(web.pausedTimeLimits)) { web.pausedTimeLimits = []; changed = true; }
    return changed;
  }

  // Applies a due pending item. item.list === "timeLimit".
  //   action "set":   value {domain, path?, minutes}  (a raise that waited out its delay)
  //   action "pause": value {domain, path?}           (stop enforcing, keep it listed)
  function applyPending(settings, item) {
    var web = settings.sites.web;
    ensureShape(web);
    var v = item.value || {};
    var key = keyOf(v);
    var cur = find(web.timeLimits, key);
    if (item.action === "set") {
      var m = normalizeMinutes(v.minutes);
      if (m === null) return;
      if (cur) cur.minutes = m;
      else {
        var entry = { domain: v.domain, minutes: m };
        if (v.path) entry.path = v.path;
        web.timeLimits.push(entry);
      }
      web.pausedTimeLimits = web.pausedTimeLimits.filter(function (l) { return keyOf(l) !== key; });
    } else if (item.action === "pause") {
      if (!cur) return;
      web.timeLimits = web.timeLimits.filter(function (l) { return l !== cur; });
      if (!find(web.pausedTimeLimits, key)) {
        var p = { domain: cur.domain, minutes: cur.minutes };
        if (cur.path) p.path = cur.path;
        web.pausedTimeLimits.push(p);
      }
    }
  }

  // ---------- history and the weekly report ----------
  // History (storage.local): { "2026-12-13": { secs: { "reddit.com": 1234 }, strikes: { "reddit.com": 3 }, hours: [24 counts] } }
  // kept for HISTORY_DAYS days. secs counts time on sites that a limit or `usage` rule watches; strikes are block screens shown.
  var HISTORY_DAYS = 400;        // how long a day is kept at all
  var HISTORY_DETAIL_DAYS = 70;  // older days are squeezed to two totals ({ s: seconds, k: block screens })
  function historyDay(history, key) {
    var d = history[key] || (history[key] = {});
    if (!d.secs) d.secs = {};
    if (!d.strikes) d.strikes = {};
    if (!Array.isArray(d.whys)) d.whys = [];
    if (!d.ai || typeof d.ai !== "object") d.ai = {};
    if (!d.hours || d.hours.length !== 24) { d.hours = []; for (var i = 0; i < 24; i++) d.hours.push(0); }
    return d;
  }
  function sumOf(o) { var t = 0; Object.keys(o || {}).forEach(function (k) { t += Number(o[k]) || 0; }); return t; }
  function historyPrune(history, nowMs) {
    var keys = Object.keys(history).sort();
    var cutoff = dayKey(nowMs - HISTORY_DAYS * 86400000), detail = dayKey(nowMs - HISTORY_DETAIL_DAYS * 86400000);
    keys.forEach(function (k) {
      if (k < cutoff) { delete history[k]; return; }
      var r = history[k];
      if (k < detail && r && !("s" in r) && (r.secs || r.strikes)) history[k] = { s: Math.round(sumOf(r.secs)), k: sumOf(r.strikes) };
    });
    return history;
  }
  // Totals for one stored day, whether it is still detailed or already squeezed.
  function dayTotals(rec) {
    if (!rec) return { secs: 0, strikes: 0 };
    if ("s" in rec) return { secs: rec.s || 0, strikes: rec.k || 0 };
    return { secs: sumOf(rec.secs), strikes: sumOf(rec.strikes) };
  }
  // Months for the long view: [{ month:"2026-12", secs, strikes, cleanDays, days }] newest first, plus streaks.
  function buildLong(history, nowMs) {
    history = history || {};
    var keys = Object.keys(history).sort();
    var today = dayKey(nowMs), months = {}, best = 0, run = 0, current = 0;
    if (!keys.length) return { months: [], bestStreak: 0, currentStreak: 0, firstDay: null, trackedDays: 0 };
    var d = new Date(keys[0] + "T12:00:00");
    var end = new Date(today + "T12:00:00");
    for (; d <= end; d.setDate(d.getDate() + 1)) {
      var k = dayKey(d.getTime());
      var t = dayTotals(history[k]);
      var m = k.slice(0, 7);
      var mo = months[m] || (months[m] = { month: m, secs: 0, strikes: 0, cleanDays: 0, days: 0 });
      mo.secs += t.secs; mo.strikes += t.strikes; mo.days++;
      if (t.strikes === 0) { mo.cleanDays++; run++; best = Math.max(best, run); } else run = 0;
    }
    current = run;
    var list = Object.keys(months).sort().reverse().map(function (x) { return months[x]; });
    return { months: list, bestStreak: best, currentStreak: current, firstDay: keys[0], trackedDays: Object.keys(history).length };
  }
  // The clean-day calendar (SUITE-SPEC §10): one month as weeks of 7 days, Monday first.
  // -> { title:"December 2026", weeks:[[{ day, key, state, today }|null ×7]], clean, tracked }
  //    state: "clean" (tracked, no block screen), "blocked", "untracked" (before tracking began) or "future"
  function monthGrid(history, year, month, nowMs) {
    history = history || {};
    var names = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
    var first = Object.keys(history).sort()[0] || null, today = dayKey(nowMs);
    var start = new Date(year, month, 1, 12), days = new Date(year, month + 1, 0).getDate();
    var lead = (start.getDay() + 6) % 7, cells = [], clean = 0, tracked = 0;
    for (var i = 0; i < lead; i++) cells.push(null);
    for (var d = 1; d <= days; d++) {
      var k = dayKey(new Date(year, month, d, 12).getTime()), st;
      if (k > today) st = "future";
      else if (!first || k < first) st = "untracked";
      else { tracked++; st = dayTotals(history[k]).strikes === 0 ? "clean" : "blocked"; if (st === "clean") clean++; }
      cells.push({ day: d, key: k, state: st, today: k === today });
    }
    while (cells.length % 7) cells.push(null);
    var weeks = [];
    for (var w = 0; w < cells.length; w += 7) weeks.push(cells.slice(w, w + 7));
    return { title: names[month] + " " + year, weeks: weeks, clean: clean, tracked: tracked };
  }
  // Progress on goals (see goalsOf in rules-text.js) from the history.
  // -> [{ text, kind, label, used, target, pct, state, detail }]  state: ok | near | over | on-track | behind | met
  function goalProgress(goals, history, nowMs) {
    history = history || {};
    var back = (new Date(nowMs).getDay() + 6) % 7;
    var today = dayKey(nowMs);
    var weekDays = [];
    for (var i = back; i >= 0; i--) weekDays.push(dayKey(nowMs - i * 86400000));
    return (goals || []).map(function (g) {
      if (g.kind === "clean") {
        var clean = 0;
        weekDays.forEach(function (k) { if (dayTotals(history[k]).strikes === 0) clean++; });
        var left = 7 - weekDays.length;
        var state = clean >= g.days ? "met" : (clean + left >= g.days ? "on-track" : "behind");
        return { text: g.text, kind: "clean", label: "Days with no block screen this week", used: clean, target: g.days, pct: Math.min(100, Math.round(clean / g.days * 100)), state: state, detail: clean + " of " + g.days + " so far" + (state === "behind" ? ": can't reach it this week" : "") };
      }
      var days = g.per === "week" ? weekDays : [today];
      var secs = 0;
      days.forEach(function (k) {
        var rec = history[k]; if (!rec || !rec.secs) return;
        Object.keys(rec.secs).forEach(function (h) { if (g.sites.some(function (s) { return hostMatches(h, s.domain); })) secs += rec.secs[h] || 0; });
      });
      var target = g.minutes * 60, pct = target ? Math.round(secs / target * 100) : 0;
      var st = secs > target ? "over" : pct >= 80 ? "near" : "ok";
      var names = g.sites.map(function (s) { return s.domain + s.path; }).join(", ");
      return { text: g.text, kind: "time", label: names + " " + (g.per === "week" ? "this week" : "today"), used: secs, target: target, pct: Math.min(100, pct), state: st, detail: "" };
    });
  }
  // weekOffset 0 = this week (Monday first), 1 = last week, ...
  function buildReport(history, nowMs, weekOffset) {
    history = history || {};
    var off = weekOffset || 0;
    var now = new Date(nowMs);
    var back = (now.getDay() + 6) % 7;
    var mondayOf = function (o) { return new Date(now.getFullYear(), now.getMonth(), now.getDate() - back - 7 * o); };
    var names = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
    var todayKey = dayKey(nowMs);
    function collect(o) {
      var m = mondayOf(o), days = [], secsBy = {}, strikesBy = {}, hours = [], tSecs = 0, tStrikes = 0, clean = 0, elapsed = 0, ai = { anthropic: 0, local: 0, cache: 0, prefilter: 0, budget: 0 };
      for (var h = 0; h < 24; h++) hours.push(0);
      for (var i = 0; i < 7; i++) {
        var d = new Date(m.getFullYear(), m.getMonth(), m.getDate() + i);
        var k = dayKey(d.getTime());
        var rec = history[k];
        var future = k > todayKey;
        var secs = 0, strikes = 0;
        if (rec) {
          Object.keys(rec.secs || {}).forEach(function (s) { secs += rec.secs[s]; secsBy[s] = (secsBy[s] || 0) + rec.secs[s]; });
          Object.keys(rec.strikes || {}).forEach(function (s) { strikes += rec.strikes[s]; strikesBy[s] = (strikesBy[s] || 0) + rec.strikes[s]; });
          (rec.hours || []).forEach(function (n, hh) { hours[hh] += n || 0; });
          Object.keys(rec.ai || {}).forEach(function (k) { if (k in ai) ai[k] += rec.ai[k] || 0; });
        }
        if (!future) { elapsed++; if (strikes === 0) clean++; }
        tSecs += secs; tStrikes += strikes;
        days.push({ date: k, label: names[i], secs: secs, strikes: strikes, future: future, today: k === todayKey });
      }
      var rank = function (o2) { return Object.keys(o2).map(function (x) { return { site: x, n: o2[x] }; }).sort(function (a, b) { return b.n - a.n; }); };
      var whys = [];
      for (var wi = 0; wi < 7; wi++) { var wk = history[dayKey(new Date(m.getFullYear(), m.getMonth(), m.getDate() + wi).getTime())]; if (wk && wk.whys) wk.whys.forEach(function (w) { whys.push(w); }); }
      whys.sort(function (a, b) { return b.t - a.t; });
      return { ai: ai, whys: whys, start: dayKey(m.getTime()), days: days, secsBySite: rank(secsBy), strikesBySite: rank(strikesBy), hours: hours, totalSecs: tSecs, totalStrikes: tStrikes, cleanDays: clean, elapsedDays: elapsed };
    }
    var cur = collect(off), prev = collect(off + 1);
    var earliest = Object.keys(history).sort()[0] || null;
    var busiest = null;
    cur.days.forEach(function (d) { if (d.strikes > 0 && (!busiest || d.strikes > busiest.strikes)) busiest = d; });
    var peakHour = -1, peakN = 0;
    cur.hours.forEach(function (n, h) { if (n > peakN) { peakN = n; peakHour = h; } });
    return Object.assign(cur, { prev: { totalSecs: prev.totalSecs, totalStrikes: prev.totalStrikes, cleanDays: prev.cleanDays, ai: prev.ai }, collectingSince: earliest, busiest: busiest, peakHour: peakHour });
  }

  return {
    MAX_MINUTES: MAX_MINUTES,
    normalizeDomain: normalizeDomain,
    normalizeMinutes: normalizeMinutes,
    hostMatches: hostMatches,
    normPath: normPath,
    dayTotals: dayTotals,
    buildLong: buildLong,
    monthGrid: monthGrid,
    goalProgress: goalProgress, unwrapProxy: unwrapProxy,
    PRESETS: PRESETS,
    normalizeTarget: normalizeTarget,
    keyOf: keyOf,
    labelOf: labelOf,
    pathMatches: pathMatches,
    matching: matching,
    find: find,
    dayKey: dayKey,
    weekKey: weekKey,
    usageMap: usageMap,
    sumDevices: sumDevices,
    aiRecord: aiRecord,
    aiOut: aiOut,
    strikeCounter: strikeCounter,
    isLoosening: isLoosening,
    ensureShape: ensureShape,
    applyPending: applyPending,
    HISTORY_DAYS: HISTORY_DAYS,
    historyDay: historyDay,
    historyPrune: historyPrune,
    buildReport: buildReport
  };
})();
