// rules-describe.js — help while writing rules: a plain-English reading of a line, "did you mean"
// for misspelt words, and suggestion chips for what usually comes next. No storage, no network.
// Needs rules-text.js (FFSRulesText).
(function (root) {
  "use strict";
  var T = root.FFSRulesText;
  var ACTIONS = ["allow", "block", "unallow", "unblock", "limit", "check", "uncheck", "hide", "unhide", "downtime", "define", "use", "lock", "ai", "friction", "scroll", "goal", "ask", "intent"];
  var CLAUSES = ["when", "delay", "priority", "message", "except", "instant", "fallback", "dry", "words", "friction", "prefilter", "trial", "on"];
  var BASICS = {
    block: "block reddit.com", allow: "allow docs.google.com", limit: "limit youtube.com 30m", hide: "hide shorts", ask: "ask x.com pause 10s every 30m", intent: "intent x.com",
    scroll: "scroll instagram.com 20 screens per visit", goal: "goal reddit.com under 2h per week", check: "check gambling", downtime: "downtime when 22:00-07:00"
  };

  function lev(a, b) {
    var m = a.length, n = b.length, d = [], i, j;
    for (i = 0; i <= m; i++) { d[i] = [i]; }
    for (j = 1; j <= n; j++) d[0][j] = j;
    for (i = 1; i <= m; i++) for (j = 1; j <= n; j++) d[i][j] = Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + (a[i - 1] === b[j - 1] ? 0 : 1));
    return d[m][n];
  }
  // closest word from a list, or null if nothing is near
  function nearest(word, list) {
    var w = String(word || "").toLowerCase(), best = null, bd = 99;
    if (!w) return null;
    list.forEach(function (c) { var d = lev(w, c); if (d < bd) { bd = d; best = c; } });
    return bd <= (w.length <= 4 ? 1 : 2) && bd < w.length ? best : null;
  }
  function mins(n) { return FFSFormat.mins(n); }
  function sitesOf(r) {
    if (!r.targets || !r.targets.length) return "";
    return r.targets.map(function (t) { return t.domain + (t.path || ""); }).join(", ");
  }

  // describe(line, defs, delaySeconds) -> { kind: "ok"|"error"|"blank"|"comment", text, fix? }
  function describe(line, defs, delaySeconds) {
    var p = T.parseLine(line, defs || {});
    if (p.kind === "blank") return { kind: "blank", text: "" };
    if (p.kind === "comment") return { kind: "comment", text: "A note, or a paused rule. Nothing here is enforced." };
    if (p.kind === "define") return { kind: "ok", text: "Gives a name to a condition so other lines can use it." + (p.note ? " " + p.note : "") };
    if (p.kind === "foreign") return { kind: "ok", text: p.note + " Kept for your other devices; nothing here changes." };
    if (p.kind === "error") {
      var out = { kind: "error", text: p.error };
      var first = String(line).trim().replace(/^\[[^\]]*\]\s*/, "").split(/\s+/)[0];
      var m = /^Unknown action/.test(p.error) ? nearest(first, ACTIONS) : null;
      if (!m && /^Unknown feature/.test(p.error)) {
        var parts = String(line).trim().split(/\s+/), nf = nearest(parts[1], Object.keys(T.HIDE_FEATURES));
        if (nf) { out.fix = parts[0] + " " + nf; out.text = "“" + parts[1] + "” isn't a feature I know. Did you mean “" + nf + "”?"; }
      }
      if (m) { out.fix = String(line).replace(first, m); out.text = "“" + first + "” isn't a rule word. Did you mean “" + m + "”?"; }
      return out;
    }
    var r = p.rule, s = sitesOf(r), a = r.action, t = "";
    var when = r.when ? " Only when its condition is true." : "";
    var d = r.delayMin != null ? FFSFormat.mins(r.delayMin) : (delaySeconds ? FFSFormat.dur(delaySeconds) + " (your default)" : null);
    var del = d ? " Taking this line out waits " + d + "." : " Taking this line out is allowed straight away, because your delay is 0.";
    if (a === "session" && r.session) {
      var se = r.session, tg = function (l) { return l.map(function (x) { return x.domain + (x.path || ""); }).join(", "); };
      t = "A focus session called \u201c" + se.name + "\u201d: " + FFSFormat.mins(se.minutes) + (se.strict ? ", strict (it can't be ended early)" : "") +
        (se.breakMin ? ", with a " + FFSFormat.mins(se.breakMin) + " break" + (se.everyMin ? " every " + FFSFormat.mins(se.everyMin) : " you can take once") : "") +
        (se.block.length ? ". It blocks " + tg(se.block) : se.only.length ? ". Only " + tg(se.only) + " stay open" : ". It blocks nothing by itself; your other rules stay on") +
        ". Start it from Rules > Session or with the keyboard shortcut." + (p.note ? " " + p.note : "");
      return { kind: "ok", text: t };
    }
    if (a === "block") t = r.terms ? "Blocks searches containing certain words." : "Blocks " + (s || "everything it names") + "." + (r.dry ? " Dry run: only counted in the Report." : del);
    else if (a === "allow") t = "Lets " + s + " through even if a block covers it. Adding this line waits out the delay, because it loosens things.";
    else if (a === "unblock" || a === "unallow") t = "Cancels the matching " + (a === "unblock" ? "block" : "allow") + " line. Adding it waits out the delay.";
    else if (a === "limit") t = "Allows " + s + " for " + mins(r.minutes) + " a day, then shows the block screen." + del;
    else if (a === "hide") t = "Hides " + (r.featureName || r.feature) + " on the page." + del;
    else if (a === "unhide") t = "Shows " + (r.featureName || r.feature) + " again.";
    else if (a === "check") t = "Asks the AI to look for “" + r.cats.join(", ") + "”" + (s ? " on " + s : " on pages") + ". Needs an AI set up.";
    else if (a === "uncheck") t = "Stops the AI looking for “" + r.cats.join(", ") + "”.";
    else if (a === "ask") t = "Asks what you are here for before " + s + " opens (" + r.ask.pause + " second pause, again after " + r.ask.every + " minutes).";
    else if (a === "scroll") t = "Stops " + s + " after " + r.scroll.screens + " screens of scrolling " + (r.scroll.per === "visit" ? "in one visit" : "in a day") + ".";
    else if (a === "goal") t = r.goal && r.goal.kind === "clean" ? "A target: " + r.goal.days + " days a week with no block screen. Only measures, never blocks." : "A target: under " + mins(r.goal.minutes) + " on " + s + " per " + r.goal.per + ". Only measures, never blocks.";
    else if (a === "downtime") t = "Defines the hours your downtime rules use.";
    else if (a === "lock") t = r.noLock ? "Quiet hours: waiting changes stop counting down during this time." : "Locks the rules so nothing loosens during this time." + (r.pauseWindow ? " Waiting changes stop counting down." : "");
    else t = "Understood.";
    return { kind: "ok", text: t + (a === "goal" ? "" : when) };
  }

  // suggestions(lineText) -> [{ label, insert, replace? }] chips for what could come next
  function suggestions(line) {
    var raw = String(line == null ? "" : line);
    var trimmed = raw.replace(/^\s+/, "");
    if (trimmed && trimmed[0] === "#") return [];
    var words = trimmed.split(/\s+/).filter(Boolean);
    var endsSpace = /\s$/.test(raw);
    if (words.length === 0 || (words.length === 1 && !endsSpace)) {
      var w = (words[0] || "").toLowerCase();
      return Object.keys(BASICS).filter(function (k) { return !w || k.indexOf(w) === 0; }).map(function (k) { return { label: k, insert: BASICS[k], whole: true }; });
    }
    var act = words[0].toLowerCase();
    if (act === "hide" || act === "unhide") {
      if (words.length === 1 || (words.length === 2 && !endsSpace)) {
        var feats = Object.keys(T.HIDE_FEATURES);
        var pre = (words[1] || "").toLowerCase();
        return feats.filter(function (f) { return !pre || f.indexOf(pre) === 0; }).slice(0, 8).map(function (f) { return { label: f, insert: act + " " + f, whole: true }; });
      }
    }
    var fix = ACTIONS.indexOf(act) === -1 ? nearest(act, ACTIONS) : null;
    if (fix) return [{ label: "did you mean “" + fix + "”?", insert: fix + " " + words.slice(1).join(" "), whole: true }];
    if (endsSpace && words.length >= 2 && ["block", "allow", "limit", "ask", "intent", "scroll", "hide", "check"].indexOf(act) !== -1) {
      var have = words.map(function (x) { return x.toLowerCase(); });
      return [["when weekdays", "when weekdays"], ["delay 10m", "delay 10m"], ["message “…”", 'message "Back to work"'], ["priority 1", "priority 1"], ["except …", "except docs.google.com"]]
        .filter(function (c) { return have.indexOf(c[0].split(" ")[0]) === -1; })
        .map(function (c) { return { label: c[0], insert: c[1] }; });
    }
    if (!endsSpace && words.length >= 3) {
      var last = words[words.length - 1].toLowerCase(), n = nearest(last, CLAUSES);
      if (n && CLAUSES.indexOf(last) === -1 && !/[.\d:]/.test(last)) return [{ label: "did you mean “" + n + "”?", insert: n, replaceLast: true }];
    }
    return [];
  }

  root.FFSDescribe = { describe: describe, suggestions: suggestions, nearest: nearest, ACTIONS: ACTIONS };
})(typeof window !== "undefined" ? window : globalThis);
