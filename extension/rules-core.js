// rules-core.js — the rule engine (pure functions, no extension APIs).
// Needs limits-core.js (FFSLimits) and quiet-core.js (FFSQuiet) loaded first.
//
// STATUS: shadow mode. Nothing in the extension enforces from these rules yet;
// the options page shows the starter rules built from your current settings
// (Rules tab) and can evaluate a URL against them, so the engine can be checked
// against real browsing before it takes over.
//
// A rule: { id, name, enabled, when: Condition, then: [Action], delay? }
//
// Conditions (an object with ONE key):
//   { all:[c…] } { any:[c…] } { not:c } { always:true }
//   { site:"instagram.com" | "instagram.com/reels" }
//   { category:["gambling", …] }      the AI check matched one of these (ctx.categories)
//   { time:{ from:"23:00", to:"07:00", days:[0..6]? } }   days: 0 = Sunday; omitted = every day
//   { aiOut:true }                   the AI budget (rule `ai budget N per day`) is used up (ctx.aiOut)
//   { sleep:"active" }                a downtime schedule is running (ctx.sleepActive)
//   { usage:{ site:"instagram.com/reels", over:20 } }     minutes used today (ctx.usageSeconds)
//
// Actions (an object with one action key, plus an optional `site` target — the
// action only applies to pages on that site/section):
//   { block:"message", site? }  { allow:true }  { hide:"instagram.blockReels", site? }
//   { check:["gambling"], site? }  { limit:{ site, minutes } }
//
// Rules run top to bottom. `block` and `allow` are final (first match wins);
// `hide`, `check` and `limit` stack. `check` asks the page check about those
// categories and blocks if one matches.
// Listed by several content-script entries: parsed once per page, then reused.
var FFSRules = (typeof FFSRules !== "undefined" && FFSRules) || (function () {
  "use strict";

  var L = (typeof FFSLimits !== "undefined" ? FFSLimits : null);

  function clone(x) { return JSON.parse(JSON.stringify(x)); }
  function same(a, b) { return JSON.stringify(a) === JSON.stringify(b); }
  function keyOfCond(c) { return c && typeof c === "object" ? Object.keys(c)[0] : null; }
  // "phone" on Firefox for Android, otherwise "desktop" (used by `when device phone`)
  function defaultDevice() {
    try { return typeof navigator !== "undefined" && /Android/i.test(navigator.userAgent || "") ? "phone" : "desktop"; } catch (e) { return "desktop"; }
  }
  function lc(s) { return String(s || "").toLowerCase(); }

  // ---------- site targets ----------

  function parseSite(str) {
    return L.normalizeTarget(str); // { domain, path } or null
  }

  function siteMatches(str, host, path) {
    var t = parseSite(str);
    if (!t) return false;
    return L.hostMatches(host, t.domain) && L.pathMatches(path || "/", t);
  }

  // ---------- evaluation ----------

  function minutesOf(hhmm) { return FFSQuiet.minutesOf(hhmm); }

  function timeMatches(t, ctx) {
    var d = new Date(ctx.now);
    if (t.days && t.days.length && t.days.indexOf(d.getDay()) === -1) return false;
    if (!t.from || !t.to) return true;
    return FFSQuiet.inWindow(d.getHours() * 60 + d.getMinutes(), t.from, t.to);
  }

  function matches(c, ctx) {
    var k = keyOfCond(c);
    switch (k) {
      case "always": return !!c.always;
      case "all": return c.all.every(function (x) { return matches(x, ctx); });
      case "any": return c.any.some(function (x) { return matches(x, ctx); });
      case "not": return !matches(c.not, ctx);
      case "site": return siteMatches(c.site, ctx.host, ctx.path);
      case "category":
        return (ctx.categories || []).some(function (x) { return c.category.map(lc).indexOf(lc(x)) !== -1; });
      case "time": return timeMatches(c.time, ctx);
      case "sleep": return !!ctx.sleepActive;
      case "aiOut": return !!ctx.aiOut;
      case "strikes":
        return (ctx.strikeCount ? ctx.strikeCount(c.strikes.site, c.strikes.period === "week" ? "week" : c.strikes.period === "hour" ? "hour" : "day") : 0) >= c.strikes.n;
      case "date": {
        var dd = new Date(ctx.now);
        var ds = dd.getFullYear() + "-" + ("0" + (dd.getMonth() + 1)).slice(-2) + "-" + ("0" + dd.getDate()).slice(-2);
        return (!c.date.from || ds >= c.date.from) && (!c.date.to || ds <= c.date.to);
      }
      case "expires": return (ctx.now == null ? Date.now() : ctx.now) < c.expires;
      case "device": return (ctx.device || defaultDevice()) === c.device;
      case "usage": {
        var t = parseSite(c.usage.site);
        if (!t) return false;
        if (c.usage.period) t.period = c.usage.period;
        var secs = ctx.usageSeconds ? ctx.usageSeconds(L.keyOf(t)) : 0;
        return secs > c.usage.over * 60;
      }
      default: return false;
    }
  }

  function actionKey(a) {
    var ks = Object.keys(a || {}).filter(function (x) { return x !== "site"; });
    return ks[0] || null;
  }

  function targetApplies(a, ctx) {
    return !a.site || siteMatches(a.site, ctx.host, ctx.path);
  }

  // -> { decision: null | {type:"block"|"allow", rule, message?}, hides:[], checks:[], limits:[], fired:[ruleName] }
  function evaluate(rules, ctx) {
    var out = { decision: null, hides: [], checks: [], limits: [], fired: [] };
    for (var i = 0; i < rules.length; i++) {
      var r = rules[i];
      if (!r || r.enabled === false || !matches(r.when, ctx)) continue;
      var fired = false;
      for (var j = 0; j < r.then.length; j++) {
        var a = r.then[j];
        var k = actionKey(a);
        if (!targetApplies(a, ctx)) continue;
        fired = true;
        if (k === "allow") { out.decision = { type: "allow", rule: r.name }; out.fired.push(r.name); return out; }
        if (k === "block") {
          out.decision = { type: "block", rule: r.name, message: typeof a.block === "string" ? a.block : "Blocked by a rule." };
          out.fired.push(r.name);
          return out;
        }
        if (k === "hide") out.hides.push(a.hide);
        if (k === "limit") out.limits.push({ site: a.limit.site, minutes: a.limit.minutes, rule: r.name });
        if (k === "check") {
          a.check.forEach(function (x) { if (out.checks.indexOf(x) === -1) out.checks.push(x); });
          var hit = (ctx.categories || []).some(function (x) { return a.check.map(lc).indexOf(lc(x)) !== -1; });
          if (hit) {
            out.decision = { type: "block", rule: r.name, message: "Matched a blocked category." };
            out.fired.push(r.name);
            return out;
          }
        }
      }
      if (fired) out.fired.push(r.name);
    }
    return out;
  }

  // ---------- plain-language sentences ----------

  function describeCond(c) {
    var k = keyOfCond(c);
    switch (k) {
      case "always": return "always";
      case "all": return c.all.map(describeCond).join(" and ");
      case "any": return "(" + c.any.map(describeCond).join(" or ") + ")";
      case "not": {
        var inner = keyOfCond(c.not);
        if (inner === "site") { var nt = parseSite(c.not.site); return "the page is not on " + (nt ? L.labelOf(nt) : c.not.site); }
        if (inner === "sleep") return "downtime is not active";
        return "not (" + describeCond(c.not) + ")";
      }
      case "site": { var t = parseSite(c.site); return "the page is on " + (t ? L.labelOf(t) : c.site); }
      case "category": return "the page matches " + c.category.join(" / ");
      case "time": {
        var days = c.time.days && c.time.days.length ? " on " + c.time.days.map(function (d) { return ["Sun","Mon","Tue","Wed","Thu","Fri","Sat"][d]; }).join(",") : "";
        return "it is " + (c.time.from ? c.time.from + "–" + c.time.to : "any time") + days;
      }
      case "sleep": return "downtime is active";
      case "aiOut": return "today's AI budget is used up";
      case "device": return "on the " + c.device;
      case "expires": { var xd = new Date(c.expires); return "the trial hasn't ended (ends " + xd.getFullYear() + "-" + ("0" + (xd.getMonth() + 1)).slice(-2) + "-" + ("0" + xd.getDate()).slice(-2) + " " + ("0" + xd.getHours()).slice(-2) + ":" + ("0" + xd.getMinutes()).slice(-2) + ")"; }
      case "strikes": return (c.strikes.site === "*" ? "any site" : c.strikes.site) + " has been blocked " + c.strikes.n + " or more times " + (c.strikes.period === "week" ? "this week" : c.strikes.period === "hour" ? "within one hour today" : "today");
      case "date": return c.date.from && c.date.to ? (c.date.from === c.date.to ? "the date is " + c.date.from : "the date is " + c.date.from + " to " + c.date.to) : c.date.from ? "the date is " + c.date.from + " or later" : "the date is " + c.date.to + " or earlier";
      case "usage": { var u = parseSite(c.usage.site); return (c.usage.period === "week" ? "time this week on " : "time today on ") + (u ? L.labelOf(u) : c.usage.site) + " is over " + c.usage.over + " min"; }
      default: return "?";
    }
  }

  function describeAction(a) {
    var k = actionKey(a);
    var on = a.site ? " on " + (parseSite(a.site) ? L.labelOf(parseSite(a.site)) : a.site) : "";
    if (k === "block") return "block" + on;
    if (k === "allow") return "allow";
    if (k === "hide") return "hide " + a.hide.replace(/^[a-z]+\./, "").replace(/^block/, "").replace(/([A-Z])/g, " $1").trim().toLowerCase() + on;
    if (k === "check") return "check for " + a.check.join(" / ") + on;
    if (k === "limit") return "limit " + (parseSite(a.limit.site) ? L.labelOf(parseSite(a.limit.site)) : a.limit.site) + " to " + a.limit.minutes + " min a day";
    return "?";
  }

  function describeRule(r) {
    return "When " + describeCond(r.when) + ", " + r.then.map(describeAction).join(", then ") + ".";
  }

  // ---------- "does this edit provably tighten?" ----------

  function isAllowRule(r) { return !!r && r.then.some(function (a) { return actionKey(a) === "allow"; }); }

  // Does condition `n` provably match everything condition `o` matches?
  function covers(n, o) {
    if (same(n, o)) return true;
    var nk = keyOfCond(n), ok = keyOfCond(o);
    if (nk === "always") return true;
    if (nk === "any") {
      if (n.any.some(function (m) { return covers(m, o); })) return true;
      if (ok === "any") return o.any.every(function (om) { return n.any.some(function (m) { return covers(m, om); }); });
      return false;
    }
    if (ok === "all") {
      // fewer / weaker conjuncts in n
      if (nk === "all") return n.all.every(function (nm) { return o.all.some(function (om) { return covers(nm, om); }); });
      return o.all.some(function (om) { return covers(n, om); });
    }
    if (nk === "all") return n.all.every(function (nm) { return covers(nm, o); });
    if (nk === "not" && ok === "not") return covers(o.not, n.not);
    if (nk === "site" && ok === "site") {
      var a = parseSite(n.site), b = parseSite(o.site);
      if (!a || !b || a.domain !== b.domain) return false;
      return !a.path || a.path === b.path;
    }
    if (nk === "category" && ok === "category") {
      return o.category.every(function (x) { return n.category.map(lc).indexOf(lc(x)) !== -1; });
    }
    if (nk === "usage" && ok === "usage") {
      return same(parseSite(n.usage.site), parseSite(o.usage.site)) && n.usage.over <= o.usage.over;
    }
    if (nk === "time" && ok === "time") {
      var nd = n.time.days || [0,1,2,3,4,5,6], od = o.time.days || [0,1,2,3,4,5,6];
      if (!od.every(function (d) { return nd.indexOf(d) !== -1; })) return false;
      if (!n.time.from) return true;
      if (!o.time.from) return false;
      if (n.time.from === o.time.from && n.time.to === o.time.to) return true;
      var ns = minutesOf(n.time.from), ne = minutesOf(n.time.to), os = minutesOf(o.time.from), oe = minutesOf(o.time.to);
      if (ns === null || os === null) return false;
      if (ns < ne && os < oe) return ns <= os && ne >= oe; // both same-day windows
      if (ns >= ne && os >= oe) return ns <= os && (ne >= oe) ; // both wrap midnight
      return false;
    }
    return false;
  }

  function actionAtLeast(n, o) { // does action n restrict at least as much as o?
    var k = actionKey(o);
    if (k !== actionKey(n) || (n.site || "") !== (o.site || "")) return false;
    if (k === "block") return true;
    if (k === "hide") return n.hide === o.hide;
    if (k === "check") return o.check.every(function (x) { return n.check.map(lc).indexOf(lc(x)) !== -1; });
    if (k === "limit") return same(parseSite(n.limit.site), parseSite(o.limit.site)) && n.limit.minutes <= o.limit.minutes;
    return false;
  }

  // oldRule/newRule: a rule or null (added / deleted). Returns true only when the
  // change provably makes nothing more permitted; anything unclear is "loosening".
  function isTightening(oldRule, newRule) {
    if (!oldRule && !newRule) return true;
    var oldOn = !!oldRule && oldRule.enabled !== false;
    var newOn = !!newRule && newRule.enabled !== false;
    if (!oldOn && !newOn) return true; // disabled before and after: no effect either way
    if (!oldOn) return !isAllowRule(newRule); // switched on / added
    if (!newOn) return isAllowRule(oldRule); // switched off / deleted
    // both active: an edit
    if (!!oldRule.delay !== !!newRule.delay || oldRule.delay !== newRule.delay) {
      if (newRule.delay !== undefined && oldRule.delay !== undefined && delaySeconds(newRule.delay) < delaySeconds(oldRule.delay)) return false;
    }
    if (isAllowRule(oldRule) || isAllowRule(newRule)) {
      return same(oldRule.then, newRule.then) && covers(oldRule.when, newRule.when);
    }
    if (!covers(newRule.when, oldRule.when)) return false;
    return oldRule.then.every(function (oa) { return newRule.then.some(function (na) { return actionAtLeast(na, oa); }); });
  }

  function delaySeconds(d) {
    if (typeof d === "number") return d;
    var m = /^(\d+(?:\.\d+)?)\s*(s|m|h|d)$/.exec(String(d || ""));
    if (!m) return 0;
    return Number(m[1]) * { s: 1, m: 60, h: 3600, d: 86400 }[m[2]];
  }

  // ---------- starter rules from today's settings ----------

  var HIDE_LABELS = {
    "youtube.blockHomepage": "homepage feed", "youtube.blockShorts": "Shorts", "youtube.blockSidebar": "recommended sidebar",
    "youtube.blockComments": "comments", "youtube.blockPreviews": "thumbnail previews",
    "reddit.blockHomepage": "homepage feed", "reddit.blockSubredditFeed": "subreddit feeds", "reddit.blockSidebar": "sidebar",
    "instagram.blockHomeFeed": "home feed", "instagram.blockReels": "Reels", "instagram.blockExplore": "explore",
    "instagram.blockStories": "stories", "snapchat.blockStories": "Stories", "snapchat.blockSpotlight": "Spotlight"
  };
  var SITE_OF = { youtube: "youtube.com", reddit: "reddit.com", instagram: "instagram.com", snapchat: "snapchat.com" };

  function rulesFromSettings(settings) {
    var rules = [];
    var n = 0;
    function add(name, when, then, extra) {
      rules.push(Object.assign({ id: "r" + (++n), name: name, enabled: true, when: when, then: then }, extra || {}));
    }
    var sites = settings.sites || {};
    var web = sites.web || {};
    function siteList(list) { return list.map(function (d) { return { site: d }; }); }
    function anyOfSites(list) { return list.length === 1 ? { site: list[0] } : { any: siteList(list) }; }

    var sl = sites.sleep || {};
    var tg = sl.toggles || {};
    var filterMode = tg.blockAllSites === false;

    // Downtime
    if (!filterMode) {
      add("Downtime blocks every website", { sleep: "active" }, [{ block: "Downtime: browsing is paused." }]);
    } else {
      if (tg.allowlistOnly) {
        var allow = sl.webAllowlist || [];
        if (allow.length) {
          add("Downtime: Sleep allowlist sites stay usable", { all: [{ sleep: "active" }, anyOfSites(allow)] }, [{ allow: true }]);
        }
        add("Downtime: only the Sleep allowlist",
          allow.length ? { all: [{ sleep: "active" }, { not: anyOfSites(allow) }] } : { sleep: "active" },
          [{ block: "Downtime: this site isn't on your Sleep allowlist." }]);
      }
    }

    // Normal allowlist beats everything below (outside allowlist-only downtime, handled above)
    (web.allowlist || []).forEach(function (d) { add("Allowed website: " + d, { site: d }, [{ allow: true }]); });
    // Blocked websites
    (web.hostBlocklist || []).forEach(function (d) {
      add("Blocked website: " + d, { site: d }, [{ block: d + " is on your blocked websites list." }]);
    });
    // Downtime filter mode: extra categories, on ordinary sites only (YouTube and
    // Reddit keep their own filters), after the allowlist and blocked-website rules.
    if (filterMode && (sl.webBlocklist || []).length) {
      add("Downtime: extra blocked categories",
        { all: [{ sleep: "active" }, { not: { site: "youtube.com" } }, { not: { site: "reddit.com" } }] },
        [{ check: sl.webBlocklist.slice() }]);
    }
    // Time limits
    ((web.timeLimits || [])).forEach(function (l) {
      var key = (l.domain || "") + (l.path || "");
      add("Limit: " + key, { site: key }, [{ limit: { site: key, minutes: l.minutes } }]);
    });
    // Category lists
    if ((web.blocklist || []).length) {
      add("Web: blocked categories",
        { all: [{ not: { site: "youtube.com" } }, { not: { site: "reddit.com" } }] },
        [{ check: web.blocklist.slice() }]);
    }
    ["youtube", "reddit"].forEach(function (s) {
      var bl = (sites[s] || {}).blocklist || [];
      if (bl.length) add(siteName(s) + ": blocked categories", { site: SITE_OF[s] }, [{ check: bl.slice() }]);
    });
    // Block toggles -> hide rules
    ["youtube", "reddit", "instagram", "snapchat"].forEach(function (s) {
      var t = (sites[s] || {}).toggles || {};
      Object.keys(t).forEach(function (key) {
        if (key.indexOf("block") !== 0 || !t[key]) return;
        var id = s + "." + key;
        add(siteName(s) + ": hide " + (HIDE_LABELS[id] || key), { site: SITE_OF[s] }, [{ hide: id, site: SITE_OF[s] }]);
      });
    });
    return rules;
  }

  function siteName(s) { return { youtube: "YouTube", reddit: "Reddit", instagram: "Instagram", snapchat: "Snapchat" }[s] || s; }

  return {
    matches: matches,
    evaluate: evaluate,
    describeRule: describeRule,
    describeCond: describeCond,
    isTightening: isTightening,
    covers: covers,
    rulesFromSettings: rulesFromSettings,
    delaySeconds: delaySeconds
  };
})();
if (typeof module !== "undefined" && module.exports) module.exports = FFSRules;
