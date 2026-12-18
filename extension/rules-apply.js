// rules-apply.js — applies the written rules (rules-text.js) to the rest of the
// extension, and converts the old per-site settings into rule lines once.
// Needs limits-core.js, quiet-core.js, rules-core.js and rules-text.js loaded first.
//
// Once sites.rules.migrated is true, the written rules are the ONLY source of
// blocking: the old per-site switches and lists are left in storage untouched
// (as a backup) but no longer read. Until then the old settings still apply.
// Listed by several content-script entries: parsed once per page, then reused.
var FFSApply = (typeof FFSApply !== "undefined" && FFSApply) || (function () {
  "use strict";

  var L = typeof FFSLimits !== "undefined" ? FFSLimits : null;
  var TOGGLE_NAMES = {
    youtube: ["blockHomepage", "blockShorts", "blockSidebar", "blockComments", "blockPreviews"],
    reddit: ["blockHomepage", "blockSubredditFeed", "blockSidebar"],
    instagram: ["blockHomeFeed", "blockReels", "blockExplore", "blockStories"],
    snapchat: ["blockStories", "blockSpotlight"]
  };

  // Older versions pre-filled "blocked websites" with these Reddit/YouTube front-ends. Nothing is built in any more;
  // the list is only used so that old pre-filled entries aren't turned into a rule line when old settings are converted.
  var LEGACY_SEEDED_HOSTS = [
    "docs.invidious.io", "eddrit.com", "eu.safereddit.com", "inv.nadeko.net",
    "inv.thepixora.com", "invidious.nerdvpn.de", "l.opnxng.com", "libreddit.bus-hit.me",
    "libreddit.diffraction.dev", "libreddit.eu.org", "libreddit.privacydev.net", "libreddit.projectsegfau.lt",
    "lr.ggtyler.dev", "lr.n8pjl.ca", "lr.ptr.moe", "lr.quitaxd.online",
    "r.darrennathanael.com", "red.arancia.click", "red.artemislena.eu", "red.ngn.tf",
    "reddit.adminforge.de", "reddit.idevicehacked.com", "reddit.invak.id", "reddit.nerdvpn.de",
    "reddit.owo.si", "reddit.rtrace.io", "redlib.4o1x5.dev", "redlib.baczek.me",
    "redlib.bunk.lol", "redlib.catsarch.com", "redlib.cow.rip", "redlib.dnfetheus.xyz",
    "redlib.ducks.party", "redlib.freedit.eu", "redlib.frontendfriendly.xyz", "redlib.incogniweb.net",
    "redlib.jaydenha.uk", "redlib.kareem.one", "redlib.mask.sh", "redlib.matthew.science",
    "redlib.minihoot.site", "redlib.nadeko.net", "redlib.nezumi.party", "redlib.nirn.quest",
    "redlib.nohost.network", "redlib.orangenet.cc", "redlib.perennialte.ch", "redlib.privacy.com.de",
    "redlib.privacy.deals", "redlib.privacyredirect.com", "redlib.privadency.com", "redlib.private.coffee",
    "redlib.r4fo.com", "redlib.reallyaweso.me", "redlib.scanash.xyz", "redlib.seasi.dev",
    "redlib.thebunny.zone", "redlib.tux.pizza", "redlib.xn--hackerhhle-kcb.org", "redlib.zaggy.nl",
    "rl.blitzw.in", "rl.bloat.cat", "rl.rootdo.com", "troddit.com",
    "yt.chocolatemoo53.com"
  ];

  function isMigrated(sites) { return !!(sites && sites.rules && sites.rules.migrated); }
  function linesOf(sites) {
    var r = sites && sites.rules;
    return r && Array.isArray(r.lines) ? r.lines : [];
  }

  var cache = { key: null, rules: [] };
  function rulesOf(sites) {
    var lines = linesOf(sites);
    var key = lines.join("\n");
    if (cache.key !== key) {
      var rules = [];
      try { rules = FFSRulesText.parsedRules(lines); } catch (e) { rules = []; }
      cache = { key: key, rules: rules };
    }
    return cache.rules;
  }

  // ---------- today's usage (cached; refreshed by loadUsage) ----------
  var usageSecs = {};
  var strikeFn = function () { return 0; };
  var aiUsage = null;
  function loadUsage(cb) {
    try {
      chrome.storage.local.get(["ffs_usage_v1", "ffs_usage_others_v1", "ffs_strikes_v1", "ffs_ai_usage_v1"], function (d) {
        var u = d && d.ffs_usage_v1;
        aiUsage = (d && d.ffs_ai_usage_v1) || null;
        usageSecs = L.usageMap(u, Date.now(), d && d.ffs_usage_others_v1);
        strikeFn = L.strikeCounter(d && d.ffs_strikes_v1, Date.now());
        if (cb) cb(usageSecs);
      });
    } catch (e) { if (cb) cb(usageSecs); }
  }
  function usageFn(k) { return usageSecs[k] || 0; }

  function evaluateFor(sites, host, path) {
    var rules = rulesOf(sites);
    if (rules.length === 0) return { decision: null, checks: [], hides: [], downtime: false };
    return FFSRulesText.evaluate(rules, {
      host: host, path: path || "/", now: Date.now(), sleepActive: false, usageSeconds: usageFn, strikeCount: function (s, p) { return strikeFn(s, p); }, categories: [],
      aiOut: L.aiOut(aiUsage, FFSRulesText.aiBudget(rules), Date.now())
    });
  }

  // The settings object a site's content script should use. `raw` is the stored
  // `sites`; `key` is youtube|reddit|instagram|snapchat|web.
  function effectiveSite(raw, key, host, path) {
    var base = JSON.parse(JSON.stringify((raw && raw[key]) || {}));
    if (!isMigrated(raw)) return base;
    var res = evaluateFor(raw, host, path);
    var names = TOGGLE_NAMES[key];
    if (names) {
      var t = {};
      names.forEach(function (n) { t[n] = res.hides.indexOf(key + "." + n) !== -1; });
      if (key === "youtube") t.useTranscripts = !(base.toggles && base.toggles.useTranscripts === false);
      base.toggles = t;
    }
    if (key === "youtube" || key === "reddit") { base.blocklist = res.checks.slice(); base.ruleNotes = (res.checkRules || []).slice(); base.allowTopics = (res.allows || []).slice(); base.checkFilters = res.checkFilters || {}; }
    if (key === "reddit") { base.subredditBlock = ((res.creators && res.creators.block) || []).map(function (b) { return { name: b.handle, rule: b.rule, message: b.message }; }); base.subredditAllow = ((res.creators && res.creators.allow) || []).slice(); }
    if (key === "youtube") { base.creatorBlock = ((res.creators && res.creators.block) || []).slice(); base.creatorAllow = ((res.creators && res.creators.allow) || []).slice(); }
    if (key === "web") { base.blocklist = []; base.allowlist = []; base.timeLimits = []; base.hostBlocklist = []; }
    return base;
  }

  // ---------- old settings -> rule lines ----------

  function mins(sec) { return Math.ceil((Number(sec) || 0) / 60); }
  function durStr(m) {
    if (m <= 0) return "0m";
    var h = Math.floor(m / 60), r = m % 60;
    return (h ? h + "h" : "") + (r ? r + "m" : "");
  }
  function catTok(c) {
    c = String(c).replace(/[",]/g, " ").replace(/\s+/g, " ").trim();
    return /^[A-Za-z0-9_-]+$/.test(c) ? c : '"' + c + '"';
  }
  function catList(arr) { return arr.map(catTok).filter(function (x) { return x !== '""'; }).join(", "); }
  function hostTok(entry) {
    var t = L.normalizeTarget(entry);
    return t ? t.domain + (t.path || "") : null;
  }

  var DAY = ["sun", "mon", "tue", "wed", "thu", "fri", "sat"];
  function minutesOfHM(s) { var m = /^(\d{1,2}):(\d{2})$/.exec(s); return m ? Number(m[1]) * 60 + Number(m[2]) : 0; }

  function downtimeCondition(entry) {
    var p = /^R\|([0-6](?:,[0-6])*)\|(\d{1,2}:\d{2})\|(\d{1,2}:\d{2})$/.exec(entry);
    if (!p) return null;
    var days = p[1].split(",").map(Number).filter(function (d, i, a) { return a.indexOf(d) === i; }).sort();
    var S = p[2], E = p[3], sm = minutesOfHM(S), em = minutesOfHM(E);
    if (sm === em) return null;
    var all7 = days.length === 7;
    var names = function (ds) { return ds.map(function (d) { return DAY[d]; }).join(","); };
    if (sm < em) return S + "-" + E + (all7 ? "" : " " + names(days));
    if (all7) return S + "-" + E;
    var next = days.map(function (d) { return (d + 1) % 7; }).sort();
    var first = S + "-00:00 " + names(days);
    if (em === 0) return first;
    return "(" + first + ") or (00:00-" + E + " " + names(next) + ")";
  }

  var FEATURE_NAME = {};
  (function () {
    var m = FFSRulesText.HIDE_FEATURES;
    Object.keys(m).forEach(function (name) { FEATURE_NAME[m[name]] = name; });
  })();

  function legacyToLines(sites) {
    var out = [];
    var defMin = mins(sites.rules && sites.rules.delaySeconds);
    function clause(sec) {
      var m = mins(sec);
      return m === defMin ? "" : " delay " + durStr(m);
    }
    function group(title, lines) { if (lines.length) { out.push("# " + title + " (imported from your old settings)"); lines.forEach(function (l) { out.push(l); }); } }
    function hidesFor(key, site) {
      var res = [];
      var t = (site && site.toggles) || {};
      (TOGGLE_NAMES[key] || []).forEach(function (n) {
        if (t[n]) res.push("hide " + FEATURE_NAME[key + "." + n] + clause(site.delaySeconds));
      });
      return res;
    }
    var yt = sites.youtube || {}, rd = sites.reddit || {}, web = sites.web || {};
    var ytl = hidesFor("youtube", yt);
    if ((yt.blocklist || []).length && catList(yt.blocklist)) ytl.push("check " + catList(yt.blocklist) + " on youtube.com" + clause(yt.delaySeconds));
    group("YouTube", ytl);
    var rdl = hidesFor("reddit", rd);
    if ((rd.blocklist || []).length && catList(rd.blocklist)) rdl.push("check " + catList(rd.blocklist) + " on reddit.com" + clause(rd.delaySeconds));
    group("Reddit", rdl);
    group("Instagram", hidesFor("instagram", sites.instagram || {}));
    group("Snapchat", hidesFor("snapchat", sites.snapchat || {}));

    var wl = [];
    var wc = clause(web.delaySeconds);
    if ((web.blocklist || []).length && catList(web.blocklist)) wl.push("check " + catList(web.blocklist) + wc);
    var allow = (web.allowlist || []).map(hostTok).filter(Boolean);
    if (allow.length) wl.push("allow " + allow.join(" ") + wc);
    var seed = {};
    LEGACY_SEEDED_HOSTS.forEach(function (h) { seed[h] = true; });
    var hosts = (web.hostBlocklist || []).filter(function (h) { return !seed[String(h).toLowerCase()]; }).map(hostTok).filter(Boolean);
    if (hosts.length) wl.push("block " + hosts.join(" ") + wc);
    group("Web", wl);

    var ll = [];
    var lc = clause(sites.limits && sites.limits.delaySeconds);
    (web.timeLimits || []).forEach(function (e) {
      if (!e || !e.domain || !e.minutes) return;
      ll.push("limit " + e.domain + (e.path || "") + " " + durStr(Math.max(1, Math.round(e.minutes))) + lc);
    });
    group("Daily limits", ll);

    var sl = sites.sleep || {};
    var sc = clause(sl.delaySeconds);
    var dl = [];
    (sl.schedules || []).forEach(function (e) {
      var c = downtimeCondition(String(e));
      if (c) dl.push("downtime " + c + sc);
    });
    if (dl.length) {
      var blockAll = !(sl.toggles && sl.toggles.blockAllSites === false);
      var allowOnly = !blockAll && !!(sl.toggles && sl.toggles.allowlistOnly);
      if (blockAll || allowOnly) dl.push("block everything when downtime" + sc);
      if (allowOnly) {
        var sa = (sl.webAllowlist || []).map(hostTok).filter(Boolean);
        if (sa.length) dl.push("allow " + sa.join(" ") + " when downtime" + sc);
      }
      if (!blockAll && (sl.webBlocklist || []).length && catList(sl.webBlocklist)) dl.push("check " + catList(sl.webBlocklist) + " when downtime" + sc);
    }
    group("Downtime", dl);
    return out;
  }

  // The old lists are inert after migration (a full copy is kept in local storage by
  // the caller); empty them so the synced settings have room for rules.
  function trimLegacy(s) {
    function clear(o, keys) { if (o) keys.forEach(function (k) { if (Array.isArray(o[k])) o[k] = []; }); }
    clear(s.youtube, ["blocklist", "pausedBlocklist"]);
    clear(s.reddit, ["blocklist", "pausedBlocklist"]);
    clear(s.web, ["blocklist", "pausedBlocklist", "allowlist", "pausedAllowlist", "hostBlocklist", "pausedHostBlocklist", "timeLimits", "pausedTimeLimits"]);
    clear(s.sleep, ["schedules", "webBlocklist", "webAllowlist"]);
  }

  // -> { sites (new object), lines, backup, tooBig } ; unchanged when already migrated
  function migrate(sites, maxChars) {
    if (isMigrated(sites)) return { changed: false, sites: sites };
    var backup = JSON.parse(JSON.stringify(sites));
    var next = JSON.parse(JSON.stringify(sites));
    next.rules = next.rules || { delaySeconds: 0, lines: [] };
    var add = legacyToLines(next);
    var lines = (next.rules.lines || []).slice();
    // Skip imports the person already wrote by hand.
    add.forEach(function (l) { if (l.charAt(0) === "#" || lines.indexOf(l) === -1) lines.push(l); });
    next.rules.lines = lines;
    next.rules.migrated = true;
    trimLegacy(next);
    if (maxChars && JSON.stringify(next).length > maxChars) return { changed: false, sites: sites, tooBig: true };
    // every imported line has to parse
    var bad = FFSRulesText.parseAll(lines).filter(function (p) { return p.kind === "error"; });
    if (bad.length) return { changed: false, sites: sites, errors: bad };
    return { changed: true, sites: next, lines: add, backup: backup };
  }

  // Plan how to bring this device's rules in line with rules text fetched from a URL.
  // The remote text is treated like an edit made in the editor: tightening lines apply
  // now, loosening ones wait out their delay, and a `lock when` rule refuses loosening.
  function planRemote(settings, text, maxChars) {
    var ex = FFSRulesText.expandGroups(String(text || "").split(/\r?\n/));
    if (ex.errors.length) return { error: "Line " + ex.errors[0].n + ": " + ex.errors[0].error };
    // finished trial lines are not wanted any more
    var newLines = FFSRulesText.pruneExpired(ex.lines.map(function (l) { return l.trim(); }), Date.now()).lines;
    var parsed = FFSRulesText.parseAll(newLines);
    var bad = parsed.filter(function (q) { return q.kind === "error"; });
    if (bad.length) return { error: "Line " + bad[0].n + ": " + bad[0].error };
    var rules = settings.sites.rules || {};
    var oldLines = Array.isArray(rules.lines) ? rules.lines : [];
    var diff = FFSRulesText.diffLines(oldLines, newLines, rules.delaySeconds || 0);
    var all = diff.adds.concat(diff.removes);
    all.forEach(function (x) { x.loosens = !x.instant; });
    var locked = false;
    if (all.some(function (x) { return x.loosens; })) {
      try {
        locked = FFSRulesText.lockActive(FFSRulesText.parsedRules(oldLines), { host: "", path: "/", now: Date.now(), sleepActive: false, usageSeconds: function () { return 0; } });
      } catch (e) { locked = false; }
    }
    all.forEach(function (x) { if (!x.instant && !x.delaySeconds) { x.instant = true; x.loosens = false; } });
    var lines = oldLines.slice();
    diff.removes.filter(function (x) { return x.instant; }).forEach(function (x) { var i = lines.indexOf(x.line); if (i !== -1) lines.splice(i, 1); });
    diff.adds.filter(function (x) { return x.instant; }).forEach(function (x) { lines.push(x.line); });
    var next = JSON.parse(JSON.stringify(settings.sites));
    next.rules.lines = lines;
    if (maxChars && JSON.stringify(next).length > maxChars) return { error: "That's more rules than the synced settings can hold." };
    // pending loosening edits that the remote no longer wants are dropped
    var pending = (settings.pending || []).filter(function (pp) {
      if (pp.list !== "rulesLine") return true;
      var wanted = newLines.indexOf(pp.value) !== -1;
      return pp.action === "add" ? wanted : !wanted;
    });
    var queue = [];
    if (!locked) {
      diff.adds.filter(function (x) { return !x.instant; }).concat(diff.removes.filter(function (x) { return !x.instant; })).forEach(function (x) {
        var action = diff.adds.indexOf(x) !== -1 ? "add" : "remove";
        if (pending.some(function (pp) { return pp.list === "rulesLine" && pp.action === action && pp.value === x.line; })) return;
        queue.push({ action: action, value: x.line, delaySeconds: x.delaySeconds || 0 });
      });
    }
    var skipped = locked ? all.filter(function (x) { return x.loosens; }).length : 0;
    return {
      lines: lines, queue: queue, pending: pending, locked: locked, skipped: skipped,
      instant: all.filter(function (x) { return x.instant; }).length, changed: all.length > 0 || pending.length !== (settings.pending || []).length
    };
  }

  // the rule lines as they will be once every waiting (delayed) change has applied
  function effectiveLines(settings) {
    var rules = (settings.sites && settings.sites.rules) || {};
    var lines = (Array.isArray(rules.lines) ? rules.lines : []).slice();
    (settings.pending || []).forEach(function (pp) {
      if (pp.list !== "rulesLine") return;
      var i = lines.indexOf(pp.value);
      if (pp.action === "add" && i === -1) lines.push(pp.value);
      if (pp.action === "remove" && i !== -1) lines.splice(i, 1);
    });
    return lines;
  }

  return {
    effectiveLines: effectiveLines,
    planRemote: planRemote,
    isMigrated: isMigrated,
    linesOf: linesOf,
    rulesOf: rulesOf,
    loadUsage: loadUsage,
    evaluateFor: evaluateFor,
    effectiveSite: effectiveSite,
    legacyToLines: legacyToLines,
    migrate: migrate,
    trimLegacy: trimLegacy,
    durStr: durStr
  };
})();
if (typeof module !== "undefined" && module.exports) module.exports = FFSApply;
