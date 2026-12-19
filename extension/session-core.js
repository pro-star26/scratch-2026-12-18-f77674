// session-core.js — named sessions and the warnings before things start or end (SUITE-SPEC.md §10). Pure: no
// browser APIs, so tests/session-test.js runs it in jsc. The background keeps the running session in
// storage.local as FFSSession.KEY and the last one started as FFSSession.LAST_KEY.
//
//   session deep 50m strict break 5m every 25m block reddit.com, instagram
//     work 25 m, break 5 m, work 25 m … until 50 m are up. During a break the session's own blocks pause; a strict
//     session still refuses loosening (it holds a lock until its end, breaks included).
//   session deep 50m strict break 5m
//     one break of 5 m you can take when you like.
(function (root) {
  "use strict";
  var KEY = "ffs_session_v1", LAST_KEY = "ffs_session_last";
  var MIN = 60000;

  function norm(n) { return String(n || "").toLowerCase().replace(/[\s_-]+/g, ""); }

  // Every session line in force: [{ name, minutes, strict, breakMin, everyMin, start, block, only, line }]
  function specs(T, lines) {
    var out = [];
    (lines || []).forEach(function (l) {
      var p = T.parseLine(String(l), {});
      if (p.kind === "rule" && p.rule.session) { var s = Object.assign({}, p.rule.session, { line: p.rule.text }); if (!find(out, s.name)) out.push(s); }
    });
    return out;
  }
  // The same name, ignoring case, spaces, - and _ (as the Pixel reads lock.json's session name)
  function find(list, name) { var k = norm(name); return (list || []).filter(function (s) { return norm(s.name) === k; })[0] || null; }

  function start(spec, nowMs) {
    return { name: spec.name, line: spec.line || "", started: nowMs, until: nowMs + spec.minutes * MIN, strict: !!spec.strict,
      breakMin: spec.breakMin || 0, everyMin: spec.everyMin || 0, block: spec.block || [], only: spec.only || [], breakAt: null, endAt: null };
  }
  function endsAt(st) { return st ? Math.min(st.until || 0, st.endAt || Infinity) : 0; }

  // -> { on, onBreak, breakEnds, nextBreak, ends, canBreak }
  function phase(st, nowMs) {
    var ends = endsAt(st);
    var out = { on: !!st && ends > nowMs, onBreak: false, breakEnds: null, nextBreak: null, ends: ends, canBreak: false };
    if (!out.on) return out;
    if (st.everyMin && st.breakMin) {
      var cycle = (st.everyMin + st.breakMin) * MIN, k = Math.floor((nowMs - st.started) / cycle), base = st.started + k * cycle;
      if (nowMs - base >= st.everyMin * MIN) { out.onBreak = true; out.breakEnds = Math.min(base + cycle, ends); }
      else if (base + st.everyMin * MIN < ends) out.nextBreak = base + st.everyMin * MIN;
    } else if (st.breakMin) {
      if (st.breakAt && nowMs < st.breakAt + st.breakMin * MIN) { out.onBreak = true; out.breakEnds = Math.min(st.breakAt + st.breakMin * MIN, ends); }
      out.canBreak = !st.breakAt;
    }
    return out;
  }

  // The one break of a session without `every` -> { st } or { error }
  function takeBreak(st, nowMs) {
    var ph = phase(st, nowMs);
    if (!ph.on) return { error: "No session is running." };
    if (!st.breakMin) return { error: "This session has no break." };
    if (st.everyMin) return { error: "This session's breaks come by themselves." };
    if (st.breakAt) return { error: "The break has been used." };
    return { st: Object.assign({}, st, { breakAt: nowMs }) };
  }

  // Ending early: refused when strict; otherwise it waits the rule delay (like the topic session). -> { st } or { error }
  function endEarly(st, nowMs, delaySeconds) {
    if (!phase(st, nowMs).on) return { error: "No session is running." };
    if (st.strict) return { error: "A strict session can't be ended early. It ends at its time." };
    return { st: Object.assign({}, st, { endAt: Math.min(endsAt(st), nowMs + Math.max(0, Number(delaySeconds) || 0) * 1000) }) };
  }

  function onTarget(t, host, path, L) {
    if (!L.hostMatches(host, t.domain)) return false;
    return !t.path || String(path || "/").toLowerCase().indexOf(String(t.path).toLowerCase()) === 0;
  }
  // Does the running session block this page? -> null or { message, rule }   (L: FFSLimits, for hostMatches)
  function blocks(st, host, path, nowMs, L) {
    var ph = phase(st, nowMs);
    if (!ph.on || ph.onBreak) return null;
    host = String(host || "").toLowerCase().replace(/^www\./, "");
    var rule = st.line || "session " + st.name;
    if (st.block.length && st.block.some(function (t) { return onTarget(t, host, path, L); }))
      return { message: "Blocked during your session \u201c" + st.name + "\u201d.", rule: rule };
    if (st.only.length && !st.only.some(function (t) { return onTarget(t, host, path, L); }))
      return { message: "Only the sites your session \u201c" + st.name + "\u201d names are open now.", rule: rule };
    return null;
  }

  // `start 09:00 weekdays`: is it due now? (within 2 minutes of the time, on one of its days, not started today)
  var DAYS = { sun: 0, mon: 1, tue: 2, wed: 3, thu: 4, fri: 5, sat: 6 };
  function dayOk(days, d) {
    if (!days || days === "daily") return true;
    if (days === "weekdays") return d >= 1 && d <= 5;
    if (days === "weekends") return d === 0 || d === 6;
    return days.split(",").some(function (x) { return DAYS[x] === d; });
  }
  function startTime(spec, nowMs, dayOffset) {
    if (!spec.start) return null;
    var m = /^(\d{1,2}):(\d{2})$/.exec(spec.start.at); if (!m) return null;
    var d = new Date(nowMs); d.setDate(d.getDate() + (dayOffset || 0)); d.setHours(Number(m[1]), Number(m[2]), 0, 0);
    return dayOk(spec.start.days, d.getDay()) ? d.getTime() : null;
  }
  function dueStart(spec, nowMs, lastStartedMs) {
    var t = startTime(spec, nowMs, 0);
    if (t === null || nowMs < t || nowMs >= t + 2 * MIN) return false;
    return !(lastStartedMs && lastStartedMs >= t - MIN);
  }

  // ---------- warnings (SUITE-SPEC §10): at 10 m and at 1 m before a lock, limit, downtime or session starts or ends
  var WORDS = {
    lock: function () { return "Locks in "; },
    lockEnd: function () { return "Lock ends in "; },
    downtime: function () { return "Downtime in "; },
    downtimeEnd: function () { return "Downtime ends in "; },
    session: function (e) { return "Session " + e.what + " in "; },
    sessionEnd: function (e) { return "Session " + e.what + " ends in "; },
    breakStart: function () { return "Break in "; },
    breakEnd: function () { return "Break ends in "; },
    limit: function (e) { return "Limit for " + e.what + " reached in "; }
  };
  function text(e, leftMs, F) { return WORDS[e.kind](e) + F.left(leftMs); }
  var THRESHOLDS = [10 * MIN, MIN];
  // events: [{ kind, at, what? }]; shown: { key: true } of warnings already given (kept by the caller).
  // -> [{ key, text }] to show now. A 10 m warning is skipped when the 1 m one is already due.
  function due(events, nowMs, shown, F) {
    var out = [];
    (events || []).forEach(function (e) {
      if (!WORDS[e.kind] || !(e.at > nowMs)) return;
      var left = e.at - nowMs, id = e.kind + "|" + (e.what || "") + "|" + Math.round(e.at / MIN);
      var th = THRESHOLDS.filter(function (t) { return left <= t; });
      if (!th.length) return;
      var t = th[th.length - 1], key = id + "|" + t / MIN;
      if (shown && shown[key]) return;
      out.push({ key: key, keys: th.map(function (x) { return id + "|" + x / MIN; }), text: text(e, t, F) }); // the words name the mark: "in 10 m", "in 1 m"
    });
    return out;
  }

  // The next start/end of downtime and of lock rules within the next 11 minutes, by looking every 30 s.
  // T: FFSRulesText, rules: parsed. -> [{ kind, at }]
  function ruleEvents(T, rules, nowMs) {
    var ctx = function (t) { return { host: "", path: "/", now: t, sleepActive: false, usageSeconds: function () { return 0; }, strikeCount: function () { return 0; }, categories: [] }; };
    var out = [];
    var watch = function (has, on, kindOn, kindOff) {
      if (!has) return;
      var now0;
      try { now0 = on(nowMs); } catch (e) { return; }
      for (var t = nowMs + 30000; t <= nowMs + 11 * MIN; t += 30000) {
        var v; try { v = on(t); } catch (e) { return; }
        if (v !== now0) { out.push({ kind: v ? kindOn : kindOff, at: t }); return; }
      }
    };
    var lockRules = rules.filter(function (r) { return r.action === "lock" && !r.noLock; });
    watch(lockRules.length, function (t) { return lockRules.some(function (r) { return T.lockActive([r], ctx(t)); }); }, "lock", "lockEnd");
    watch(rules.some(function (r) { return r.action === "downtime"; }), function (t) { return T.downtimeActive(rules, ctx(t)); }, "downtime", "downtimeEnd");
    return out;
  }
  // Events of a running session (its end, its breaks) and of sessions due to start by `start HH:MM`.
  function sessionEvents(st, specList, nowMs) {
    var out = [], ph = phase(st, nowMs);
    if (ph.on) {
      out.push({ kind: "sessionEnd", at: ph.ends, what: st.name });
      if (ph.onBreak && ph.breakEnds < ph.ends) out.push({ kind: "breakEnd", at: ph.breakEnds });
      if (ph.nextBreak) out.push({ kind: "breakStart", at: ph.nextBreak });
    }
    (specList || []).forEach(function (s) {
      var t = startTime(s, nowMs, 0);
      if (t === null || t <= nowMs) t = startTime(s, nowMs, 1);
      if (t !== null && t > nowMs && !(ph.on && norm(st.name) === norm(s.name))) out.push({ kind: "session", at: t, what: s.name });
    });
    return out;
  }

  root.FFSSession = { KEY: KEY, LAST_KEY: LAST_KEY, specs: specs, find: find, start: start, phase: phase, endsAt: endsAt, takeBreak: takeBreak,
    endEarly: endEarly, blocks: blocks, dueStart: dueStart, due: due, ruleEvents: ruleEvents, sessionEvents: sessionEvents, text: text };
})(typeof self !== "undefined" ? self : this);
