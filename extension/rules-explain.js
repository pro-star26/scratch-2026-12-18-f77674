// rules-explain.js — "why was this blocked?" (explain) and the rule conflict checker.
// Loaded after rules-text.js; adds explain() and findConflicts() to FFSRulesText.
(function (T) {
  "use strict";
  var I = T._i;
  var buildDefs = I.buildDefs;
  var cmp = I.cmp;
  var downtimeActive = I.downtimeActive;
  var evaluate = I.evaluate;
  var parseLine = I.parseLine;
  var shareCat = I.shareCat;
  var targetScore = I.targetScore;
  var whenTrue = I.whenTrue;

  // ---------- "why was this blocked?": every line that touches an address, and what happened to it ----------
  function explain(rules, ctx) {
    var down = !!ctx.sleepActive || downtimeActive(rules, ctx);
    var cx = Object.assign({}, ctx, { sleepActive: down });
    var res = evaluate(rules, ctx);
    var rows = [], scored = [];
    rules.forEach(function (r) {
      if (r.action === "downtime" || r.action === "lock") return;
      if (r.action === "goal") return; // goals only measure
      var score = targetScore(r, cx.host, cx.path);
      if (score < 0) return; // doesn't cover this address at all
      var row = { line: r.text, action: r.action, state: "", why: "" };
      if (!whenTrue(r, cx)) { row.state = "inactive"; row.why = "its condition is not true right now"; rows.push(row); return; }
      if (r.creators) { row.state = "other"; row.why = r.named === "subreddit" ? "applies to those communities (the block screen shows on their pages)" : "applies to those creators (the block screen shows on their pages)"; rows.push(row); return; }
      if (r.action === "ask") { row.state = "other"; row.why = "asks what you are here for before the page opens (" + r.ask.pause + "s pause, again after " + r.ask.every + " min)"; rows.push(row); return; }
      if (r.action === "scroll") { row.state = "other"; row.why = "stops this page after " + r.scroll.screens + " screens of scrolling " + (r.scroll.per === "visit" ? "in one visit" : "in a day"); rows.push(row); return; }
      if (r.action === "block" && r.dry) { row.state = "other"; row.why = "dry run: nothing is blocked, matches are only counted in the Report"; rows.push(row); return; }
      if (r.terms && r.action === "block") row.why = "only matters when you search for those words";
      row.pri = r.priority || 0; row.score = score; row.r = r; scored.push(row); rows.push(row);
    });
    var cands = scored.filter(function (x) { return x.r.action === "block" || x.r.action === "allow"; });
    var live = [];
    cands.forEach(function (c) {
      var kind = c.r.action === "block" ? "unblock" : "unallow";
      var u = scored.filter(function (y) { return y.r.action === kind && cmp(y.pri, y.score, c.pri, c.score) >= 0 && (!y.r.terms || (c.r.terms && shareCat(y.r.terms, c.r.terms))); })[0];
      if (u) { c.state = "cancelled"; c.why = "cancelled by “" + u.line + "”"; u.cancelsLine = c.line; } else live.push(c);
    });
    var win = null;
    live.forEach(function (c) {
      if (!win || cmp(c.pri, c.score, win.pri, win.score) > 0 || (cmp(c.pri, c.score, win.pri, win.score) === 0 && c.r.action === "block" && win.r.action !== "block")) win = c;
    });
    live.forEach(function (c) {
      if (c === win) { c.state = "wins"; c.why = c.r.action === "block" ? "this is the line that blocks the page" : "this line allows the page"; return; }
      c.state = "lost";
      if (c.pri !== win.pri) c.why = "beaten by “" + win.line + "”, which has " + (win.pri > c.pri ? "higher" : "lower") + " priority";
      else if (c.score !== win.score) c.why = "beaten by “" + win.line + "”, which is more specific";
      else c.why = "same priority and specificity as “" + win.line + "”, and a block beats an allow";
    });
    scored.forEach(function (x) {
      if (x.state) return;
      var a = x.r.action;
      x.state = "other";
      if (a === "unblock" || a === "unallow") { x.state = x.cancelsLine ? "wins" : "other"; x.why = x.cancelsLine ? "cancels “" + x.cancelsLine + "”" : "nothing to cancel here"; }
      else if (a === "check") x.why = "asks the AI to look for “" + x.r.cats.join(", ") + "” on this page" + (res.checks.map(function (c) { return c.toLowerCase(); }).indexOf(x.r.cats[0].toLowerCase()) === -1 ? " (cancelled, or this page is allowed)" : "");
      else if (a === "uncheck") x.why = "stops the AI looking for “" + x.r.cats.join(", ") + "” here";
      else if (a === "hide") x.why = "hides " + x.r.feature + (res.hides.indexOf(x.r.feature) === -1 ? " (cancelled by an unhide)" : "");
      else if (a === "unhide") x.why = "shows " + x.r.feature + " again";
    });
    rows.forEach(function (x) { delete x.r; delete x.pri; delete x.score; delete x.cancelsLine; });
    return { verdict: res.decision ? { type: res.decision.type, rule: res.decision.rule } : null, checks: res.checks, hides: res.hides, downtime: down, rows: rows };
  }

  // ---------- rule conflict checker ----------
  // -> [{ kind, level:"warn"|"info", lines:[1-based numbers], msg }]
  function findConflicts(lines) {
    var out = [], items = [];
    var clean = lines.map(function (x) { return String(x).trim(); });
    var defs = buildDefs(clean.filter(Boolean));
    clean.forEach(function (t, i) {
      if (!t || t.charAt(0) === "#") return;
      var p = parseLine(t, defs);
      if (p.kind === "rule") items.push({ n: i + 1, text: t, r: p.rule });
    });
    var key = function (r) { return (r.targets || []).map(function (x) { return x.domain + (x.path ? "/" + x.path : ""); }).sort().join(","); };
    var sameWhen = function (a, b) { return JSON.stringify(a.r.when || null) === JSON.stringify(b.r.when || null); };
    var add = function (kind, level, a, b, msg) { out.push({ kind: kind, level: level, lines: [a.n, b.n], msg: msg }); };
    for (var i = 0; i < items.length; i++) {
      for (var j = i + 1; j < items.length; j++) {
        var a = items[i], b = items[j];
        if (a.text === b.text) { add("duplicate", "info", a, b, "Lines " + a.n + " and " + b.n + " are identical; one can go."); continue; }
        var skip = { downtime: 1, lock: 1, check: 1, uncheck: 1, hide: 1, unhide: 1 };
        if (skip[a.r.action] || skip[b.r.action]) continue;
        var names = a.r.creators || b.r.creators;
        var samePlace = names ? (a.r.creators && b.r.creators && a.r.named === b.r.named && a.r.creators.some(function (h) { return b.r.creators.indexOf(h) !== -1; })) : (a.r.targets && b.r.targets && key(a.r) === key(b.r));
        if (!samePlace) continue;
        var acts = [a.r.action, b.r.action].sort().join("+");
        var pa = a.r.priority || 0, pb = b.r.priority || 0;
        if (acts === "allow+block") {
          var blockL = a.r.action === "block" ? a : b, allowL = blockL === a ? b : a;
          if (!sameWhen(a, b)) { add("overlap", "info", a, b, "Lines " + a.n + " and " + b.n + " cover the same address under different conditions; make sure they can't overlap in a way you don't want."); continue; }
          var pbk = blockL.r.priority || 0, pal = allowL.r.priority || 0;
          if (pbk === pal) add("tie", "warn", a, b, "Line " + blockL.n + " (block) and line " + allowL.n + " (allow) cancel each other out on the same address, and the block wins. Give the allow a higher priority if you meant it to win.");
          else add("priority", "info", a, b, "Line " + (pbk > pal ? allowL.n : blockL.n) + " never wins: line " + (pbk > pal ? blockL.n : allowL.n) + " has higher priority on the same address.");
        } else if (acts === "block+unblock" || acts === "allow+unallow") {
          var base = (a.r.action === "block" || a.r.action === "allow") ? a : b, cancel = base === a ? b : a;
          if (sameWhen(a, b) && (cancel.r.priority || 0) >= (base.r.priority || 0)) add("cancelled", "warn", a, b, "Line " + base.n + " is cancelled by line " + cancel.n + ", so it does nothing.");
        } else if (a.r.action === "limit" && b.r.action === "limit") {
          if (a.r.minutes !== b.r.minutes || a.r.period !== b.r.period) add("limits", "info", a, b, "Lines " + a.n + " and " + b.n + " both limit the same address; the stricter one applies.");
        } else if (a.r.action === b.r.action && (a.r.action === "block" || a.r.action === "allow") && sameWhen(a, b) && !a.r.terms && !b.r.terms && !names) {
          add("redundant", "info", a, b, "Lines " + a.n + " and " + b.n + " do the same thing" + (pa === pb ? "." : " (at different priorities)."));
        }
      }
    }
    items.forEach(function (c) {
      if (c.r.action !== "block" || !c.r.when || c.r.terms || c.r.creators) return;
      items.forEach(function (u) {
        if (u !== c && u.r.action === "block" && !u.r.when && !u.r.terms && !u.r.creators && key(u.r) === key(c.r) && (u.r.priority || 0) >= (c.r.priority || 0)) add("shadowed", "info", c, u, "Line " + c.n + " only blocks at certain times, but line " + u.n + " already blocks the same address all the time.");
      });
    });
    return out;
  }

  // true while any `lock when …` line applies: loosening edits can't be started

  Object.assign(T, {
    explain: explain,
    findConflicts: findConflicts
  });
})(FFSRulesText);
