// rules-sync.js — two-way sync merge (mergeLines) and `group` blocks (expandGroups / collapseGroups).
// Loaded after rules-text.js; adds those functions to FFSRulesText.
(function (T) {
  "use strict";
  var I = T._i;
  var RESERVED = I.RESERVED;
  var buildDefs = I.buildDefs;
  var parseLine = I.parseLine;

  // ---------- two-way sync merge ----------
  // Three-way merge of two devices' rule lines. base = the lines both devices agreed on at the last sync
  // (null the first time). A line survives if either device has it, unless a device removed it since base.
  // Conflicts resolve toward the STRICTER option: a removal is not allowed to delete a line the other device
  // changed (it just becomes the changed line), and two different limits for the same site keep the smaller.
  function mergeLines(base, local, remote) {
    var clean = function (a) { return (a || []).map(function (l) { return String(l).trim(); }).filter(Boolean); };
    base = base === null || base === undefined ? null : clean(base);
    local = clean(local); remote = clean(remote);
    var set = function (a) { var o = {}; a.forEach(function (l) { o[l] = true; }); return o; };
    var inB = base ? set(base) : null, inL = set(local), inR = set(remote);
    var keep = function (l) {
      if (!inL[l] && !inR[l]) return false;
      if (inB && inB[l] && (!inL[l] || !inR[l])) return false; // removed by one side since the last sync
      return true;
    };
    var out = [], seen = {};
    local.forEach(function (l) { if (keep(l) && !seen[l]) { seen[l] = true; out.push(l); } });
    var prev = null;
    remote.forEach(function (l) {
      if (keep(l) && !seen[l]) {
        seen[l] = true;
        var at = prev !== null && seen[prev] ? out.indexOf(prev) : -1;
        if (at === -1) out.push(l); else out.splice(at + 1, 0, l);
      }
      prev = l;
    });
    var notes = [];
    // the same limit written twice with different amounts: keep the stricter one
    var best = {};
    var parsed = out.map(function (l) { try { return parseLine(l, buildDefs(out)); } catch (e) { return { kind: "error" }; } });
    parsed.forEach(function (p, i) {
      if (p.kind !== "rule" || p.rule.action !== "limit" || !p.rule.targets || !p.rule.targets[0]) return;
      var t = p.rule.targets[0];
      var key = t.domain + "|" + (t.path || "") + "|" + (p.rule.period || "day") + "|" + JSON.stringify(p.rule.when || null);
      (best[key] = best[key] || []).push({ i: i, minutes: p.rule.minutes });
    });
    var drop = {};
    Object.keys(best).forEach(function (k) {
      var g = best[k];
      if (g.length < 2) return;
      g.sort(function (a, b) { return a.minutes - b.minutes; });
      g.slice(1).forEach(function (x) { drop[x.i] = true; notes.push("kept the stricter limit: " + out[g[0].i] + " (dropped " + out[x.i] + ")"); });
    });
    out = out.filter(function (l, i) { return !drop[i]; });
    // a line one side deleted while the other side edited it: the edit stays (it is a different line), nothing to do.
    var lostByRemote = 0, gainedFromRemote = 0, gainedFromLocal = 0;
    out.forEach(function (l) { if (!inL[l]) gainedFromRemote++; if (!inR[l]) gainedFromLocal++; });
    local.forEach(function (l) { if (!seen[l] || out.indexOf(l) === -1) lostByRemote++; });
    return { lines: out, notes: notes, fromRemote: gainedFromRemote, fromLocal: gainedFromLocal, removedLocally: lostByRemote };
  }

  // ---------- group blocks ----------
  // Editor syntax:   group exams when weekdays:        (or `group exams:` = always on, `group exams off:` = no switch of its own)
  //                      block youtube.com
  // is stored as `use exams when weekdays` + `[exams] block youtube.com`.
  var GROUP_HEAD = /^group\s+([a-z][a-z0-9_-]*)\s*(.*?)\s*:\s*$/i;
  function expandGroups(textLines) {
    var out = [], errors = [], cur = null;
    textLines.forEach(function (raw, i) {
      var line = String(raw);
      var indented = /^\s+\S/.test(line);
      var t = line.trim();
      var hm = !indented || !cur ? GROUP_HEAD.exec(t) : null;
      if (hm && /^group\b/i.test(t)) {
        var name = hm[1].toLowerCase(), rest = hm[2].trim();
        if (RESERVED.indexOf(name) !== -1) errors.push({ n: i + 1, error: '"' + name + '" is already a word in the language; pick another group name.' });
        cur = name;
        if (rest.toLowerCase() === "off") return;
        out.push("use " + name + (rest ? " " + rest : ""));
        return;
      }
      if (/^group\b/i.test(t) && t.slice(-1) !== ":") {
        errors.push({ n: i + 1, error: "A group block starts with e.g. `group exams when weekdays:` (with the colon), then indented lines." });
        return;
      }
      if (cur && indented) {
        if (!t || t[0] === "#") { out.push(t); return; }
        if (t[0] === "[") { errors.push({ n: i + 1, error: "Lines inside a group block are tagged automatically; remove the [tag]." }); out.push(t); return; }
        out.push("[" + cur + "] " + t);
        return;
      }
      if (t) cur = null;
      out.push(t);
    });
    return { lines: out, errors: errors };
  }
  // stored lines -> editor text lines (one block per group with exactly one `use` line or none)
  function collapseGroups(lines) {
    var uses = {}, tagged = {}, order = [];
    lines.forEach(function (l) {
      var t = String(l).trim();
      var u = /^use\s+([a-z][a-z0-9_-]*)\b(.*)$/i.exec(t);
      var g = /^\[([a-z][a-z0-9_-]*)\]\s*(.+)$/i.exec(t);
      if (u) { var n = u[1].toLowerCase(); (uses[n] = uses[n] || []).push(u[2].trim()); if (order.indexOf(n) === -1) order.push(n); }
      if (g) { var m = g[1].toLowerCase(); (tagged[m] = tagged[m] || []).push(g[2]); if (order.indexOf(m) === -1) order.push(m); }
    });
    var out = [], done = {};
    lines.forEach(function (l) {
      var t = String(l).trim();
      var u = /^use\s+([a-z][a-z0-9_-]*)\b/i.exec(t);
      var g = /^\[([a-z][a-z0-9_-]*)\]\s*(.+)$/i.exec(t);
      var name = u ? u[1].toLowerCase() : g ? g[1].toLowerCase() : null;
      if (!name || !(tagged[name] && tagged[name].length)) { out.push(l); return; }
      var us = uses[name] || [];
      if (us.length > 1) {
        // several `use` lines: keep them as written, and the block header says it has no switch of its own
        if (u) { out.push(l); return; }
      } else if (u) return; // folded into the header
      if (done[name]) return;
      done[name] = true;
      out.push("group " + name + (us.length === 1 ? (us[0] ? " " + us[0] : "") : " off") + ":");
      tagged[name].forEach(function (x) { out.push("    " + x); });
    });
    return out;
  }


  Object.assign(T, {
    mergeLines: mergeLines,
    expandGroups: expandGroups,
    collapseGroups: collapseGroups
  });
})(FFSRulesText);
