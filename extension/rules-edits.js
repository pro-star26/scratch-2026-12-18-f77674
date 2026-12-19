// rules-edits.js — which edits wait: loosening/tightening, delays, friction, trials.
// Loaded after rules-text.js; adds diffLines(), addsInstantly(), removesInstantly(), linkedRules(),
// stampTrials(), trialEnd(), isExpired(), pruneExpired(), setDelaysOff(), delaysOff().
(function (T) {
  "use strict";
  var I = T._i;
  var buildDefs = I.buildDefs;
  var parseLine = I.parseLine;
  var parsedRules = I.parsedRules;
  var shareCat = I.shareCat;
  var targetsOverlap = I.targetsOverlap;

  // ---------- which edits wait ----------
  // Adding a restricting line, or removing a loosening line, only tightens: instant.
  // Adding allow / unblock / uncheck / unhide, or removing a restricting line, loosens
  // and waits. A line's own `delay` sets how long removing IT waits; the delay on a
  // loosening line can only lengthen the wait, never shorten it below the default.
  // TESTING SWITCH: while true every loosening edit applies at once (per-line `delay` clauses and the
  // default delay are ignored). Set to false to bring the delays back.
  var DELAYS_OFF = false;
  var LOOSENERS = ["allow", "unblock", "uncheck", "unhide"];

  function kindOf(line, defs) {
    var p = parseLine(line, defs);
    if (p.kind === "rule") return { loosens: LOOSENERS.indexOf(p.rule.action) !== -1, rule: p.rule, define: null };
    if (p.kind === "define") return { loosens: false, rule: null, define: p.name };
    if (p.kind === "use") return { loosens: false, rule: null, define: null, use: { name: p.name, delayMin: p.delayMin } };
    // a "not on this device" line does nothing here, but it is still a rule on other devices: it waits exactly as
    // its action would (adding allow/unblock/… or taking out a block, limit, … waits), so sync can't loosen early
    if (p.kind === "foreign") return { loosens: LOOSENERS.indexOf(p.action) !== -1, rule: null, define: null, foreign: { delayMin: p.delayMin, friction: p.friction } };
    return { loosens: null, rule: null, define: null };
  }

  // The rules an exception line cancels: its wait is at least as long as theirs.
  function linkedRules(rule, oldRules) {
    return oldRules.filter(function (o) {
      if (rule.action === "uncheck") {
        var named = oldRules.some(function (x) { return x.action === "check" && shareCat(rule.cats, x.cats) && targetsOverlap(rule.targets, x.targets); });
        // cancels checks of the same name; an allowed topic that names none can soften any check it overlaps
        return o.action === "check" && targetsOverlap(rule.targets, o.targets) && (!named || shareCat(rule.cats, o.cats));
      }
      if (rule.creators) {
        if (rule.action === "unblock") return o.action === "block" && !!o.creators && shareCat(rule.creators, o.creators);
        if (rule.action === "allow") return (o.action === "check" || (o.action === "block" && (!o.creators || shareCat(rule.creators, o.creators)))) && targetsOverlap(rule.targets, o.targets);
        if (rule.action === "unallow") return o.action === "allow" && !!o.creators && shareCat(rule.creators, o.creators);
      }
      if (rule.action === "unblock") return o.action === "block" && (rule.terms ? !!(o.terms && shareCat(rule.terms, o.terms)) : true) && targetsOverlap(rule.targets, o.targets);
      if (rule.action === "allow") return (o.action === "block" || o.action === "check") && targetsOverlap(rule.targets, o.targets);
      if (rule.action === "unhide") return o.action === "hide" && o.feature === rule.feature;
      return false;
    });
  }

  function addDelaySeconds(line, defaultSec, defs, oldRules) {
    if (DELAYS_OFF) return 0;
    var k = kindOf(line, defs);
    var best = Math.max(defaultSec || 0, k.rule && k.rule.delayMin != null ? k.rule.delayMin * 60 : 0, k.use && k.use.delayMin != null ? k.use.delayMin * 60 : 0, k.foreign && k.foreign.delayMin != null ? k.foreign.delayMin * 60 : 0);
    if (k.rule && oldRules) {
      linkedRules(k.rule, oldRules).forEach(function (o) {
        var d = o.delayMin != null ? o.delayMin * 60 : (defaultSec || 0);
        if (d > best) best = d;
      });
    }
    return best;
  }
  function removeDelaySeconds(line, defaultSec, defs) {
    if (DELAYS_OFF) return 0;
    var k = kindOf(line, defs);
    if (k.rule && k.rule.delayMin != null) return k.rule.delayMin * 60;
    if (k.use && k.use.delayMin != null) return k.use.delayMin * 60;
    if (k.foreign && k.foreign.delayMin != null) return k.foreign.delayMin * 60;
    return defaultSec || 0;
  }

  // Switching a group on (adding a `use`) only tightens if the group holds no loosening lines;
  // switching one off (removing a `use`) only loosens if the group holds restricting lines.
  var RESTRICTORS = ["block", "limit", "check", "hide", "downtime", "lock", "unallow", "ai", "friction", "scroll", "ask"];
  function groupFacts(lines) {
    var f = { loosen: {}, restrict: {} };
    var defs = buildDefs(lines);
    lines.forEach(function (l) {
      var p = parseLine(l, defs);
      if (p.kind !== "rule" || !p.rule.group) return;
      if (LOOSENERS.indexOf(p.rule.action) !== -1) f.loosen[p.rule.group] = true;
      if (RESTRICTORS.indexOf(p.rule.action) !== -1 && !p.rule.dry) f.restrict[p.rule.group] = true;
    });
    return f;
  }

  function addsInstantly(line, oldDefNames, defs, gf) {
    var k = kindOf(line, defs);
    if (k.use) return !(gf && gf.loosen[k.use.name]);
    if (k.define) return (oldDefNames || []).indexOf(k.define) === -1; // a brand-new name affects nothing yet
    if (k.loosens === null) return true; // blank / comment
    if (k.rule && (k.rule.dry || k.rule.action === "goal")) return true; // a dry-run line or a goal blocks nothing
    return !k.loosens;
  }
  function removesInstantly(line, defs, gf) {
    var k = kindOf(line, defs);
    if (k.use) return !(gf && gf.restrict[k.use.name]);
    if (k.define) return false;
    if (k.loosens === null) return true;
    if (k.rule && (k.rule.dry || k.rule.action === "goal")) return true; // removing a dry-run line or a goal loosens nothing
    return k.loosens;
  }

  // Friction: loosening a line that carries `friction [Nm]` needs a typed reason, and a cooldown (default 5 min)
  // is added before the normal delay even starts.
  function addFriction(item, minutes) {
    if (!minutes || DELAYS_OFF) return;
    item.frictionSeconds = minutes * 60;
    item.needsReason = true;
    item.delaySeconds = (item.delaySeconds || 0) + item.frictionSeconds;
  }
  // an `allow` / `unblock` / … line cancels old lines: the strongest friction among them applies
  function frictionOfAdd(line, defs, oldRules) {
    var k = kindOf(line, defs), best = 0;
    if (k.rule) linkedRules(k.rule, oldRules).forEach(function (o) { if ((o.friction || 0) > best) best = o.friction; });
    if (k.rule && (k.rule.friction || 0) > best) best = k.rule.friction; // `allow x friction`: loosening on the line itself
    return best;
  }
  // `friction all`: every loosening change needs friction (the strongest such line already in force)
  function globalFriction(rules) {
    var best = 0;
    (rules || []).forEach(function (r) { if ((r.frictionAll || 0) > best) best = r.frictionAll; });
    return best;
  }

  // oldLines/newLines: arrays of strings -> { adds:[{line,instant,delaySeconds}], removes:[…] }
  function diffLines(oldLines, newLines, defaultSec) {
    var norm = function (s) { return String(s).trim(); };
    var o = oldLines.map(norm).filter(Boolean), n = newLines.map(norm).filter(Boolean);
    var oldDefs = buildDefs(o), newDefs = buildDefs(n);
    var oldRules = parsedRules(o);
    var gFric = globalFriction(oldRules);
    var oldNames = Object.keys(oldDefs);
    var gfNew = groupFacts(n), gfOld = groupFacts(o);
    var adds = [], removes = [];
    var oc = {}; o.forEach(function (l) { oc[l] = (oc[l] || 0) + 1; });
    var nc = {}; n.forEach(function (l) { nc[l] = (nc[l] || 0) + 1; });
    Object.keys(nc).forEach(function (l) {
      var extra = nc[l] - (oc[l] || 0);
      for (var i = 0; i < extra; i++) {
        var instant = addsInstantly(l, oldNames, newDefs, gfNew);
        var item = { line: l, instant: instant, delaySeconds: instant ? 0 : addDelaySeconds(l, defaultSec, newDefs, oldRules) };
        if (!instant) addFriction(item, Math.max(frictionOfAdd(l, newDefs, oldRules), gFric));
        adds.push(item);
      }
    });
    Object.keys(oc).forEach(function (l) {
      var gone = oc[l] - (nc[l] || 0);
      for (var i = 0; i < gone; i++) {
        var instant = removesInstantly(l, oldDefs, gfOld);
        var item = { line: l, instant: instant, delaySeconds: instant ? 0 : removeDelaySeconds(l, defaultSec, oldDefs) };
        if (!instant) { var kk = kindOf(l, oldDefs); addFriction(item, Math.max((kk.rule && (kk.rule.friction || kk.rule.frictionAll)) || (kk.use && kk.use.friction) || (kk.foreign && kk.foreign.friction) || 0, gFric)); }
        removes.push(item);
      }
    });
    return { adds: adds, removes: removes };
  }

  // ---------- trials ----------
  function pad2(n) { return ("0" + n).slice(-2); }
  function stampOf(ms) {
    var d = new Date(ms);
    return d.getFullYear() + "-" + pad2(d.getMonth() + 1) + "-" + pad2(d.getDate()) + "T" + pad2(d.getHours()) + ":" + pad2(d.getMinutes());
  }
  // `trial 2h` -> `trial until 2026-12-10T20:00` (the clock starts now); other lines are unchanged
  function stampTrials(lines, nowMs) {
    var defs = buildDefs(lines);
    return lines.map(function (line) {
      var p = parseLine(line, defs);
      var tm = p.kind === "rule" ? p.rule.trialMin : p.kind === "use" ? p.trialMin : null;
      if (!tm) return line;
      var hash = line.indexOf("#");
      var head = hash === -1 ? line : line.slice(0, hash), tail = hash === -1 ? "" : line.slice(hash);
      var at = stampOf(Math.ceil((nowMs + tm * 60000) / 60000) * 60000);
      var out = head.replace(/\btrial\s+(?!until\b)\S+/i, "trial until " + at);
      return out + tail;
    });
  }
  // the end time (ms) of a stamped trial line, else null
  function trialEnd(line) {
    var m = /\btrial\s+until\s+(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})\b/i.exec(String(line));
    return m ? new Date(+m[1], +m[2] - 1, +m[3], +m[4], +m[5]).getTime() : null;
  }
  function isExpired(line, nowMs) {
    if (/^\s*#/.test(line)) return false;
    var e = trialEnd(line);
    return e !== null && e <= nowMs;
  }
  function pruneExpired(lines, nowMs) {
    var keep = lines.filter(function (l) { return !isExpired(l, nowMs); });
    return { lines: keep, removed: lines.length - keep.length };
  }


  // Was a testing switch that made every change instant; anyone could flip it from the settings page's developer
  // console. It does nothing now: delays always apply.
  function setDelaysOff(v) { DELAYS_OFF = false; }
  function delaysOff() { return DELAYS_OFF; }

  Object.assign(T, {
    stampTrials: stampTrials,
    trialEnd: trialEnd,
    isExpired: isExpired,
    pruneExpired: pruneExpired,
    setDelaysOff: setDelaysOff,
    delaysOff: delaysOff,
    linkedRules: linkedRules,
    diffLines: diffLines,
    addsInstantly: addsInstantly,
    removesInstantly: removesInstantly
  });
})(FFSRulesText);
